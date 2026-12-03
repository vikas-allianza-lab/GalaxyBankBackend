
package com.abcbank.portal.controller;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.abcbank.portal.requests.ApiException;
import com.abcbank.portal.requests.AuditLog;
import com.abcbank.portal.requests.Caller;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;

@RestController
public class ThemeController {

    private static final String THEME_TABLE = "public.\"MB008007\"";
    private static final String BANK_TABLE = "public.\"MB008002\"";

    private static final Pattern HEX =
            Pattern.compile("^#[0-9A-Fa-f]{6}$");

    private static final Pattern LOGO =
            Pattern.compile(
                "^(https://[^\\s<>\"']+|data:image/(png|jpeg|webp|gif);base64,[A-Za-z0-9+/]+={0,2})$"
            );

    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    private final AuditLog audit;

    public ThemeController(
            JdbcTemplate db,
            ObjectMapper mapper,
            AuditLog audit) {
        this.db = db;
        this.mapper = mapper;
        this.audit = audit;
    }

    /**
     * Initialize theme table.
     * Bank master is optional during startup.
     */
    @PostConstruct
    void init() {

        db.execute(
            "CREATE TABLE IF NOT EXISTS " + THEME_TABLE + " (" +
            "code VARCHAR(100) PRIMARY KEY, " +
            "theme_json TEXT NOT NULL, " +
            "updated_at TIMESTAMPTZ DEFAULT NOW()" +
            ")"
        );

        db.execute(
            "ALTER TABLE " + THEME_TABLE +
            " ADD COLUMN IF NOT EXISTS bank_id VARCHAR(100)"
        );

        // Link existing themes only when the bank master table exists.
        linkExistingBankThemes();

        seed(
            "allianza",
            defaultTheme(
                "allianza",
                "Allianza",
                "Allianza",
                "#0F766E",
                "#0B4F4A",
                "#E6F4F2"
            )
        );
    }

    /**
     * Prevent application startup failure if MB008002
     * has not yet been created or renamed.
     */
    private void linkExistingBankThemes() {

        try {
            Boolean exists = db.queryForObject(
                "SELECT to_regclass(?) IS NOT NULL",
                Boolean.class,
                "public.\"MB008002\""
            );

            if (!Boolean.TRUE.equals(exists)) {
                return;
            }

            Integer columnExists = db.queryForObject(
                "SELECT COUNT(*) FROM information_schema.columns " +
                "WHERE table_schema='public' " +
                "AND table_name='MB008002' " +
                "AND column_name='bank_code'",
                Integer.class
            );

            if (columnExists == null || columnExists == 0) {
                return;
            }

            db.update(
                "UPDATE " + THEME_TABLE + " t " +
                "SET bank_id=b.bank_code " +
                "FROM " + BANK_TABLE + " b " +
                "WHERE t.bank_id IS NULL " +
                "AND LOWER(t.code)=LOWER(b.bank_code)"
            );

        } catch (Exception e) {
            // Do not prevent the portal from starting
            // because an optional bank mapping is unavailable.
            System.err.println(
                "Theme bank mapping skipped: " + e.getMessage()
            );
        }
    }

    /**
     * Return matching bank code if the bank master exists.
     * Otherwise return null.
     */
    private String findBankId(String code) {

        try {
            Boolean exists = db.queryForObject(
                "SELECT to_regclass(?) IS NOT NULL",
                Boolean.class,
                "public.\"MB008002\""
            );

            if (!Boolean.TRUE.equals(exists)) {
                return null;
            }

            Integer columnExists = db.queryForObject(
                "SELECT COUNT(*) FROM information_schema.columns " +
                "WHERE table_schema='public' " +
                "AND table_name='MB008002' " +
                "AND column_name='bank_code'",
                Integer.class
            );

            if (columnExists == null || columnExists == 0) {
                return null;
            }

            return db.query(
                "SELECT bank_code FROM " + BANK_TABLE +
                " WHERE LOWER(bank_code)=LOWER(?) LIMIT 1",
                rs -> rs.next() ? rs.getString(1) : null,
                code
            );

        } catch (Exception e) {
            return null;
        }
    }

    private void seed(String code, Map<String, Object> theme) {

        try {
            db.update(
                "INSERT INTO " + THEME_TABLE +
                "(code, theme_json) VALUES (?,?) " +
                "ON CONFLICT (code) DO NOTHING",
                code,
                mapper.writeValueAsString(theme)
            );

        } catch (Exception e) {
            throw new IllegalStateException(
                "Could not seed theme " + code, e
            );
        }
    }

    private Map<String, Object> defaultTheme(
            String code,
            String name,
            String shortName,
            String primary,
            String primaryDark,
            String tint) {

        Map<String, Object> colors = new LinkedHashMap<>();

        colors.put("primary", primary);
        colors.put("primaryDark", primaryDark);
        colors.put("primaryTint", tint);
        colors.put("background", "#F5F7FA");
        colors.put("surface", "#FFFFFF");
        colors.put("textPrimary", "#1A2433");
        colors.put("textSecondary", "#5B6778");
        colors.put("border", "#E1E6ED");

        Map<String, Object> theme = new LinkedHashMap<>();

        theme.put("code", code);
        theme.put("name", name);
        theme.put("shortName", shortName);
        theme.put("tagline", "Secure digital banking");
        theme.put("fontFamily", "Inter, Roboto, sans-serif");
        theme.put("borderRadius", 8);
        theme.put("colors", colors);

        return theme;
    }

    private JsonNode read(String json) {

        try {
            return mapper.readTree(json);
        } catch (Exception e) {
            throw new ApiException(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "Stored theme is invalid"
            );
        }
    }

    private JsonNode find(String code) {

        List<String> rows = db.query(
            "SELECT theme_json FROM " + THEME_TABLE + " WHERE code=?",
            (rs, n) -> rs.getString(1),
            code
        );

        if (rows.isEmpty()) {
            throw new ApiException(
                HttpStatus.NOT_FOUND,
                "Theme not found: " + code
            );
        }

        return read(rows.get(0));
    }

    // PUBLIC APIs

    @GetMapping("/banks/{code}/theme")
    public JsonNode bankTheme(@PathVariable String code) {
        return find(code);
    }

    @GetMapping("/themes/{code}")
    public JsonNode byCode(@PathVariable String code) {
        return find(code);
    }

    @GetMapping("/themes")
    public List<JsonNode> list() {

        return db.query(
            "SELECT theme_json FROM " + THEME_TABLE + " ORDER BY code",
            (rs, n) -> read(rs.getString(1))
        );
    }

    // ADMIN APIs

    @PostMapping("/themes")
    public JsonNode create(
            @RequestBody JsonNode theme,
            Authentication auth,
            HttpServletRequest http) {

        return save(
            theme.path("code").asText(""),
            theme,
            true,
            auth,
            http
        );
    }

    @PutMapping("/themes/{code}")
    public JsonNode update(
            @PathVariable String code,
            @RequestBody JsonNode theme,
            Authentication auth,
            HttpServletRequest http) {

        return save(code, theme, false, auth, http);
    }

    @DeleteMapping("/themes/{code}")
    public Map<String, String> delete(
            @PathVariable String code,
            Authentication auth,
            HttpServletRequest http) {

        if ("allianza".equalsIgnoreCase(code)) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "The platform theme cannot be deleted"
            );
        }

        db.update(
            "DELETE FROM " + THEME_TABLE + " WHERE code=?",
            code
        );

        audit.record(
            Caller.of(auth),
            http,
            "DELETE",
            "theme",
            null,
            "code=" + code
        );

        return Map.of("message", "Deleted");
    }

    private JsonNode save(
            String code,
            JsonNode theme,
            boolean isNew,
            Authentication auth,
            HttpServletRequest http) {

        if (code.isBlank() ||
            !code.matches("[A-Za-z0-9._-]{1,100}")) {

            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "Invalid theme code"
            );
        }

        if (!theme.has("colors") || !theme.has("name")) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "Theme name and colors are required"
            );
        }

        validate(theme);

        try {

            List<String> matches = db.query(
                "SELECT code FROM " + THEME_TABLE +
                " WHERE LOWER(code)=LOWER(?) " +
                "ORDER BY (code = ?) DESC, updated_at ASC LIMIT 1",
                (rs, n) -> rs.getString(1),
                code,
                code
            );

            final String storedCode;

            if (isNew) {

                if (!matches.isEmpty()) {
                    throw new ApiException(
                        HttpStatus.CONFLICT,
                        "Theme code already exists: " + matches.get(0)
                    );
                }

                storedCode = code;

            } else {

                if (matches.isEmpty()) {
                    throw new ApiException(
                        HttpStatus.NOT_FOUND,
                        "Theme not found: " + code
                    );
                }

                storedCode = matches.get(0);
            }

            ObjectNode jsonNode =
                (ObjectNode) theme.deepCopy();

            jsonNode.put("code", storedCode);

            String json = mapper.writeValueAsString(jsonNode);

            // Bank mapping is optional.
            String bankId = findBankId(storedCode);

            if (isNew) {

                db.update(
                    "INSERT INTO " + THEME_TABLE +
                    "(code, theme_json, bank_id) VALUES (?,?,?)",
                    storedCode,
                    json,
                    bankId
                );

            } else {

                db.update(
                    "UPDATE " + THEME_TABLE +
                    " SET theme_json=?, " +
                    "bank_id=COALESCE(?, bank_id), " +
                    "updated_at=NOW() WHERE code=?",
                    json,
                    bankId,
                    storedCode
                );
            }

            audit.record(
                Caller.of(auth),
                http,
                isNew ? "CREATE" : "UPDATE",
                "theme",
                null,
                "code=" + storedCode
            );

            return read(json);

        } catch (ApiException e) {
            throw e;

        } catch (DuplicateKeyException e) {
            throw new ApiException(
                HttpStatus.CONFLICT,
                "Theme code already exists: " + code
            );

        } catch (Exception e) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "Unable to save theme: " + e.getMessage()
            );
        }
    }

    private void validate(JsonNode t) {

        if (t.toString().length() > 500_000) {
            bad("The theme is too large.");
        }

        text(t, "name", 100, true);
        text(t, "shortName", 50, false);
        text(t, "tagline", 150, false);

        String font = t.path("fontFamily").asText("");

        if (font.length() > 200 ||
            font.matches(".*[;{}<>\\\\].*")) {
            bad("Font family contains invalid characters.");
        }

        if (t.hasNonNull("borderRadius") &&
            (!t.get("borderRadius").isNumber() ||
             t.get("borderRadius").asInt() < 0 ||
             t.get("borderRadius").asInt() > 32)) {

            bad("Border radius must be between 0 and 32.");
        }

        String logo = t.path("logoUrl").asText("");

        if (!logo.isEmpty() &&
            (logo.length() > 300_000 ||
             !LOGO.matcher(logo).matches())) {

            bad("Logo must be an https:// link or a PNG, JPEG, WebP or GIF image.");
        }

        palette(t.path("colors"), "colors", true);

        if (t.hasNonNull("mobileColors")) {
            palette(
                t.get("mobileColors"),
                "mobileColors",
                false
            );
        }

        String css = t.path("customCss").asText("");
        String lower = css.toLowerCase(Locale.ROOT);

        if (css.length() > 20_000 ||
            lower.contains("</") ||
            lower.contains("@import") ||
            lower.contains("javascript:") ||
            lower.contains("expression(") ||
            lower.contains("<!--") ||
            lower.contains("behavior:") ||
            lower.contains("-moz-binding")) {

            bad("Custom CSS is too long or contains blocked content.");
        }
    }

    private void text(
            JsonNode t,
            String key,
            int max,
            boolean required) {

        String value = t.path(key).asText("").trim();

        if (required && value.isEmpty()) {
            bad("Theme " + key + " is required.");
        }

        if (value.length() > max ||
            value.chars().anyMatch(c -> c < 0x20) ||
            value.indexOf('<') >= 0 ||
            value.indexOf('>') >= 0) {

            bad("Theme " + key +
                " is too long or has invalid characters.");
        }
    }

    private void palette(
            JsonNode colors,
            String label,
            boolean required) {

        for (String key : List.of(
                "primary",
                "primaryDark",
                "primaryTint",
                "background",
                "surface",
                "textPrimary",
                "textSecondary",
                "border")) {

            if (!colors.hasNonNull(key)) {

                if (required) {
                    bad("Colour " + key + " is required.");
                }

                continue;
            }

            if (!HEX.matcher(
                    colors.get(key).asText()).matches()) {

                bad("Colour " + key +
                    " must look like #1A2B3C.");
            }
        }

        for (String key : List.of("secondary", "authPanel")) {

            if (colors.hasNonNull(key) &&
                !HEX.matcher(
                    colors.get(key).asText()).matches()) {

                bad("Colour " + key +
                    " must look like #1A2B3C.");
            }
        }
    }

    private static void bad(String message) {
        throw new ApiException(
            HttpStatus.BAD_REQUEST,
            message
        );
    }
}
