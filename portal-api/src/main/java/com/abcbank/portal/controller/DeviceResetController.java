
package com.abcbank.portal.controller;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.abcbank.portal.requests.ApiException;
import com.abcbank.portal.requests.AuditLog;
import com.abcbank.portal.requests.Caller;
import com.fasterxml.jackson.databind.JsonNode;

import jakarta.servlet.http.HttpServletRequest;

@RestController
@RequestMapping("/mobile-utilities/device-resets")
public class DeviceResetController {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private static final DateTimeFormatter DAY =
            DateTimeFormatter.ofPattern(
                    "dd MMM yyyy, HH:mm",
                    Locale.ENGLISH
            );

    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern(
                    "dd MMM yyyy",
                    Locale.ENGLISH
            );

    private static final Set<String> REASONS = Set.of(
            "Lost or stolen phone",
            "Changed phone",
            "App not working",
            "Other"
    );

    private static final Pattern CUSTOMER =
            Pattern.compile("^[A-Za-z0-9\\-]{3,30}$");

    private static final Pattern MOBILE =
            Pattern.compile("^[6-9][0-9]{9}$");

    private final JdbcTemplate db;
    private final AuditLog audit;

    private final Map<Long, Deque<Long>> recent =
            new ConcurrentHashMap<>();

    private volatile Boolean tableReady;

    public DeviceResetController(
            JdbcTemplate db,
            AuditLog audit) {

        this.db = db;
        this.audit = audit;
    }

    // ---------------------------------------------------------
    // RESET HISTORY
    // ---------------------------------------------------------

    @GetMapping
    public Map<String, Object> history(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize,
            Authentication auth) {

        Caller who = Caller.of(auth);

        ready();

        int size = Math.min(Math.max(pageSize, 1), 100);
        int pg = Math.max(page, 1);

        List<Object> args = new ArrayList<>();

        String where = "";

        if (!who.admin()) {
            where = " WHERE h.branch_code = ?";
            args.add(who.branch());
        }

        args.add(size);
        args.add((long) (pg - 1) * size);

        List<Map<String, Object>> rows = db.queryForList(
                """
                SELECT
                    h.*,
                    b.branch_name,
                    COALESCE(
                        NULLIF(u.full_name, ''),
                        u.user_name
                    ) AS by_name,
                    COUNT(*) OVER() AS _total
                FROM public."MB003004" h
                LEFT JOIN public."MB002002" b
                    ON b.branch_code = h.branch_code
                LEFT JOIN public."MB001001" u
                    ON u.user_id = h.created_by
                """ + where + """
                ORDER BY h.created_on DESC, h.id DESC
                LIMIT ? OFFSET ?
                """,
                args.toArray()
        );

        long total = 0;

        List<Map<String, Object>> items = new ArrayList<>();

        for (Map<String, Object> r : rows) {

            total = ((Number) r.get("_total")).longValue();

            Map<String, Object> m = new LinkedHashMap<>();

            m.put("customer", r.get("customer_no"));

            m.put(
                    "branch",
                    Objects.toString(
                            r.get("branch_name"),
                            Objects.toString(r.get("branch_code"), "—")
                    )
            );

            m.put("reason", r.get("reason"));

            m.put(
                    "by",
                    Objects.toString(r.get("by_name"), "—")
            );

            m.put(
                    "date",
                    formatDateTime(r.get("created_on"), DAY)
            );

            m.put("status", r.get("status"));

            items.add(m);
        }

        return Map.of(
                "items", items,
                "total", total,
                "page", pg,
                "pageSize", size
        );
    }

    // ---------------------------------------------------------
    // CUSTOMER LOOKUP
    // ---------------------------------------------------------

    @PostMapping("/lookup")
    public Map<String, Object> lookup(
            @RequestBody JsonNode body,
            Authentication auth) {

        Caller who = Caller.of(auth);

        ready();

        Map<String, Object> row = find(body, who, false);

        return summary(row);
    }

    // ---------------------------------------------------------
    // DEVICE RESET
    // ---------------------------------------------------------

    @PostMapping
    @Transactional(rollbackFor = Exception.class)
    public ResponseEntity<Map<String, Object>> reset(
            @RequestBody JsonNode body,
            Authentication auth,
            HttpServletRequest http) {

        Caller who = Caller.of(auth);

        ready();

        throttle(who);

        String reason = body.path("reason").asText("").trim();

        if (!REASONS.contains(reason)) {

            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "Select a reason for the reset.",
                    Map.of("reason", "Select a reason.")
            );
        }

        /*
         * Lock order:
         *
         * 1. MB003002 device registration
         * 2. MB001009 authentication sessions
         * 3. MB001008 refresh tokens
         *
         * RefreshTokenService must follow the same order.
         */
        Map<String, Object> row = find(body, who, true);

        Object deviceValue = row.get("device_id");

        if (deviceValue == null
                || deviceValue.toString().isBlank()) {

            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "No device is registered for this customer, so there is nothing to reset."
            );
        }

        long registrationId =
                ((Number) row.get("id")).longValue();

        String customerNo =
                String.valueOf(row.get("customer_no"));

        /*
         * 1. Deactivate the old device.
         *
         * Keep device_id for audit/history.
         * Do not delete the registration row.
         */
        int deactivated = db.update(
                """
                UPDATE public."MB003002"
                SET is_active = FALSE,
                    modified_by = ?,
                    modified_on = now()
                WHERE id = ?
                  AND customer_no = ?
                  AND is_active = TRUE
                """,
                who.id(),
                registrationId,
                customerNo
        );

        if (deactivated != 1) {

            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "The device registration has already changed. Please refresh and try again."
            );
        }

        /*
         * 2. Revoke all active authentication sessions.
         */
        int revokedSessions = db.update(
                """
                UPDATE public."MB001009"
                SET revoked_at = COALESCE(revoked_at, now())
                WHERE customer_id = ?
                  AND revoked_at IS NULL
                """,
                customerNo
        );

        /*
         * 3. Revoke all active refresh tokens.
         */
        int revokedTokens = db.update(
                """
                UPDATE public."MB001008"
                SET revoked_at = COALESCE(revoked_at, now())
                WHERE customer_id = ?
                  AND revoked_at IS NULL
                """,
                customerNo
        );

        /*
         * 4. Insert device reset history.
         */
        db.update(
                """
                INSERT INTO public."MB003004"
                    (
                        customer_no,
                        branch_code,
                        mobile_masked,
                        reason,
                        status,
                        created_by
                    )
                VALUES (?, ?, ?, ?, 'completed', ?)
                """,
                customerNo,
                row.get("branch_code"),
                mask(String.valueOf(row.get("mobile"))),
                reason,
                who.id()
        );

        /*
         * 5. Preserve audit logging.
         */
        audit.record(
                who,
                http,
                "DEVICE_RESET",
                "device-reset",
                registrationId,
                "customer=" + customerNo
                        + " reason=" + reason
                        + " sessionsRevoked=" + revokedSessions
                        + " refreshTokensRevoked=" + revokedTokens
        );

        Map<String, Object> out = new LinkedHashMap<>();

        out.put("customer", customerNo);

        out.put(
                "branch",
                Objects.toString(
                        row.get("branch_name"),
                        Objects.toString(row.get("branch_code"), "—")
                )
        );

        out.put("reason", reason);
        out.put("by", who.name());

        out.put(
                "date",
                ZonedDateTime.now(IST).format(DAY)
        );

        out.put("status", "completed");

        out.put("deviceDeactivated", true);
        out.put("sessionsRevoked", revokedSessions);
        out.put("refreshTokensRevoked", revokedTokens);

        return ResponseEntity
                .status(HttpStatus.CREATED)
                .body(out);
    }

    // ---------------------------------------------------------
    // CUSTOMER / DEVICE LOOKUP
    // ---------------------------------------------------------

    private Map<String, Object> find(
            JsonNode body,
            Caller who,
            boolean lock) {

        String customer =
                body.path("customerNumber").asText("").trim();

        String mobile =
                body.path("mobile").asText("").trim();

        Map<String, String> errors = new LinkedHashMap<>();

        if (!CUSTOMER.matcher(customer).matches()) {
            errors.put(
                    "customerNumber",
                    "Enter a valid customer number."
            );
        }

        if (!MOBILE.matcher(mobile).matches()) {
            errors.put(
                    "mobile",
                    "Enter a valid 10-digit mobile number."
            );
        }

        if (!errors.isEmpty()) {

            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    String.join(" ", errors.values()),
                    errors
            );
        }

        List<Object> args =
                new ArrayList<>(List.of(customer, mobile));

        String scope = "";

        if (!who.admin()) {
            scope = " AND a.branch_code = ?";
            args.add(who.branch());
        }

        /*
         * Lock only the actual device registration row.
         *
         * FOR UPDATE OF d avoids trying to lock rows
         * from the LEFT JOIN LATERAL query.
         */
        String sql = """
            SELECT
                d.id,
                d.customer_no,
                d.mobile,
                d.device_id,
                d.created_on,
                a.branch_code
            FROM public."MB003002" d
            LEFT JOIN LATERAL (
                SELECT a.branch_code
                FROM public."MB002003" a
                WHERE a.customer_no = d.customer_no
                ORDER BY a.created_on
                LIMIT 1
            ) a ON TRUE
            WHERE d.customer_no = ?
              AND d.mobile = ?
              AND d.is_active = TRUE
            """ + scope + """
            ORDER BY d.created_on DESC, d.id DESC
            LIMIT 1
            """ + (lock ? " FOR UPDATE OF d" : "");

        List<Map<String, Object>> rows =
                db.queryForList(sql, args.toArray());

        if (rows.isEmpty()) {

            throw new ApiException(
                    HttpStatus.NOT_FOUND,
                    "No registered customer matches these details."
            );
        }

        Map<String, Object> r =
                new LinkedHashMap<>(rows.get(0));

        Object code = r.get("branch_code");

        if (code != null) {

            List<String> name = db.query(
                    """
                    SELECT branch_name
                    FROM public."MB002002"
                    WHERE branch_code = ?
                    """,
                    (rs, i) -> rs.getString(1),
                    code
            );

            if (!name.isEmpty()) {
                r.put("branch_name", name.get(0));
            }
        }

        return r;
    }

    // ---------------------------------------------------------
    // LOOKUP RESPONSE
    // ---------------------------------------------------------

    private Map<String, Object> summary(
            Map<String, Object> r) {

        Map<String, Object> m = new LinkedHashMap<>();

        m.put("customerNumber", r.get("customer_no"));

        m.put(
                "branch",
                Objects.toString(
                        r.get("branch_name"),
                        Objects.toString(r.get("branch_code"), "—")
                )
        );

        m.put(
                "mobile",
                mask(String.valueOf(r.get("mobile")))
        );

        m.put(
                "device",
                r.get("device_id") == null
                        ? "No device registered"
                        : r.get("device_id").toString()
        );

        m.put(
                "registeredOn",
                formatDateTime(r.get("created_on"), DATE)
        );

        return m;
    }

    // ---------------------------------------------------------
    // DATE / TIME HELPERS
    // ---------------------------------------------------------

    private static String formatDateTime(
            Object value,
            DateTimeFormatter formatter) {

        if (value == null) {
            return "—";
        }

        Instant instant;

        if (value instanceof Timestamp timestamp) {
            instant = timestamp.toInstant();

        } else if (value instanceof OffsetDateTime offsetDateTime) {
            instant = offsetDateTime.toInstant();

        } else if (value instanceof ZonedDateTime zonedDateTime) {
            instant = zonedDateTime.toInstant();

        } else if (value instanceof Instant directInstant) {
            instant = directInstant;

        } else if (value instanceof Date date) {
            instant = date.toInstant();

        } else {
            throw new IllegalArgumentException(
                    "Unsupported database date/time type: "
                            + value.getClass().getName()
            );
        }

        return instant
                .atZone(IST)
                .format(formatter);
    }

    // ---------------------------------------------------------
    // MOBILE MASKING
    // ---------------------------------------------------------

    private static String mask(String mobile) {

        return mobile.length() < 4
                ? mobile
                : "XXXXXX" + mobile.substring(mobile.length() - 4);
    }

    // ---------------------------------------------------------
    // RESET THROTTLING
    // ---------------------------------------------------------

    private void throttle(Caller who) {

        long now = System.currentTimeMillis();

        Deque<Long> q =
                recent.computeIfAbsent(
                        who.id(),
                        k -> new ArrayDeque<>()
                );

        synchronized (q) {

            while (!q.isEmpty()
                    && now - q.peekFirst() > 60_000) {

                q.pollFirst();
            }

            if (q.size() >= 20) {

                throw new ApiException(
                        HttpStatus.TOO_MANY_REQUESTS,
                        "Too many resets in a short time. Please wait a minute."
                );
            }

            q.addLast(now);
        }
    }

    // ---------------------------------------------------------
    // DATABASE TABLE CHECK
    // ---------------------------------------------------------

    private void ready() {

        if (Boolean.TRUE.equals(tableReady)) {
            return;
        }

        Boolean ok = db.queryForObject(
                """
                SELECT
                    to_regclass('public."MB003004"') IS NOT NULL
                """,
                Boolean.class
        );

        if (!Boolean.TRUE.equals(ok)) {

            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Table MB003004 is missing. Run sql/03_mobile_utilities.sql on the database."
            );
        }

        tableReady = true;
    }
}
