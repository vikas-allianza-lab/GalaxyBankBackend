package com.abcbank.portal.controller;

import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;

import com.abcbank.portal.security.JwtService;
import com.abcbank.portal.service.LoginEmailOtpService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Timestamp;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@RestController
@RequestMapping("/auth")
public class AuthController {

    private static final Logger log = LoggerFactory.getLogger(AuthController.class);

    private final JdbcTemplate db;
    private final PasswordEncoder passwords;
    private final JwtService jwt;
    private final LoginEmailOtpService loginOtp;

    @Value("${portal.otp.value:}")
    private String otpValue;

    @Value("${portal.otp.ttl-minutes:5}")
    private long otpTtl;

    @Value("${portal.jwt.refresh-ttl-hours:8}")
    private long refreshTtlHours;

    private static final SecureRandom REFRESH_RANDOM = new SecureRandom();

    private record Pending(long userId, String username, String role, String userRole,
                           String sysRole, String branch, String name, String email,
                           String phone, Integer idleTimeout, Instant expires) {}

    private final Map<String, Pending> pending = new ConcurrentHashMap<>();

    private record PasswordChange(String encodedPassword, Instant expires) {}
    private final Map<Long, PasswordChange> passwordChanges = new ConcurrentHashMap<>();

    public AuthController(JdbcTemplate db, @org.springframework.beans.factory.annotation.Qualifier("portalPasswordEncoder") PasswordEncoder passwords, JwtService jwt,
                          LoginEmailOtpService loginOtp) {
        this.db = db;
        this.passwords = passwords;
        this.jwt = jwt;
        this.loginOtp = loginOtp;
    }

    @PostConstruct
    void initRefreshTokens() {
        db.execute("create table if not exists public.\"MB008006\" (" +
                "id bigserial primary key, user_id bigint not null, token_hash varchar(64) not null unique, " +
                "expires_at timestamptz not null, created_at timestamptz not null default now(), " +
                "revoked_at timestamptz, revoked_reason varchar(40))");

        db.execute("create table if not exists public.\"MB008008\" (" +
                "challenge_id varchar(36) primary key, user_id bigint not null, otp_hash varchar(100) not null, " +
                "expires_at timestamptz not null, attempts integer not null default 0, " +
                "last_sent_at timestamptz not null default now(), consumed_at timestamptz, " +
                "created_at timestamptz not null default now())");

        db.execute("create index if not exists idx_portal_login_otp_user " +
                "on public.\"MB008008\"(user_id)");
        db.execute("create index if not exists idx_portal_login_otp_expiry " +
                "on public.\"MB008008\"(expires_at)");
        db.update("delete from public.\"MB008008\" " +
                "where expires_at < now() - interval '1 day'");
        db.execute("alter table public.\"MB008006\" " +
                "add column if not exists revoked_reason varchar(40)");
        db.execute("create index if not exists idx_portal_auth_refresh_user " +
                "on public.\"MB008006\"(user_id)");
    }

    @PostMapping("/login")
    public Map<String, Object> login(@RequestBody Map<String, String> body) {
        String username = Objects.toString(
                body.getOrDefault("loginId", body.get("user_name")), "").trim();
        String password = body.get("password");

        if (username.isBlank() || password == null || password.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Login ID and password are required");
        }

        // Log the actual database/schema used by this running application.
        String databaseName = db.queryForObject("select current_database()", String.class);
        String schemaName = db.queryForObject("select current_schema()", String.class);

        List<Map<String, Object>> users = db.queryForList(
                "select user_id,user_name,user_role,sys_role,user_type,branch,status,bad_login," +
                        "first_name,middle_name,last_name,email,mobile,idle_timeout " +
                        "from public.\"MB001001\" where lower(user_name)=lower(?)",
                username);

        if (users.isEmpty()) {
            log.warn("LOGIN OTP DEBUG: username={} not found; database={}, schema={}",
                    username, databaseName, schemaName);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "Invalid login ID or password");
        }

        Map<String, Object> u = users.get(0);
        long uid = ((Number) u.get("user_id")).longValue();

        String email = Objects.toString(u.get("email"), "").trim();

        // Do not log passwords or OTP values. This log confirms the account/email
        // selected by the login query, without exposing the full email address.
        log.info("LOGIN OTP DEBUG: database={}, schema={}, userId={}, username={}, email={}",
                databaseName, schemaName, uid, username, maskEmail(email));

        String portalType = Objects.toString(body.get("portalType"), "ALLIANZA")
                .toUpperCase(Locale.ROOT);
        String requestedBank = Objects.toString(body.get("bankCode"), "").trim();
        String accountUserType = Objects.toString(u.get("user_type"), "STAFF")
                .toUpperCase(Locale.ROOT);

        if ("ALLIANZA".equals(portalType)) {
            if (!"ADMIN".equals(accountUserType)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "Only Super Admin users can sign in to the Allianza platform portal.");
            }
        } else if ("BANK".equals(portalType)) {
            if (requestedBank.isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Bank code is required.");
            }

            List<String> themes = db.query(
                    "select theme_json from public.\"MB008007\" where code=?",
                    (rs, n) -> rs.getString(1), requestedBank);

            if (themes.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Bank portal not found.");
            }

            if ("ADMIN".equals(accountUserType)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "Super Admin users cannot sign in through a bank portal.");
            }

            try {
                String themeName = new tools.jackson.databind.ObjectMapper()
                        .readTree(themes.get(0)).path("name").asString("");
                String userBranch = Objects.toString(u.get("branch"), "");
                List<String> userBanks = db.query(
                        "select k.bank_name from public.\"MB002002\" b " +
                                "join public.\"MB002001\" k on k.bank_code=b.bank_code " +
                                "where b.branch_code=?",
                        (rs, n) -> rs.getString(1), userBranch);

                if (userBanks.isEmpty() ||
                        userBanks.stream().noneMatch(n -> n.equalsIgnoreCase(themeName))) {
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                            "Your account is not associated with this bank portal.");
                }
            } catch (ResponseStatusException ex) {
                throw ex;
            } catch (Exception ex) {
                log.error("Unable to validate bank portal access", ex);
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                        "Unable to validate bank portal access.");
            }
        } else {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid portal type.");
        }

        if (!"ACTIVE".equalsIgnoreCase(Objects.toString(u.get("status"), ""))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "User account is not active");
        }

        int failed = ((Number) u.getOrDefault("bad_login", 0)).intValue();
        if (failed >= 5) {
            throw new ResponseStatusException(HttpStatus.LOCKED,
                    "User account is locked. Contact administrator");
        }

        List<String> hashes = db.query(
                "select password_hash from public.\"MB001002\" " +
                        "where user_id=? order by password_changed_at desc limit 1",
                (rs, n) -> rs.getString(1), uid);

        if (hashes.isEmpty() || !passwords.matches(password, hashes.get(0))) {
            db.update("update public.\"MB001001\" set bad_login=bad_login+1 where user_id=?", uid);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "Invalid login ID or password");
        }

        db.update("update public.\"MB001001\" set bad_login=0 where user_id=?", uid);

        String userType = Objects.toString(u.get("user_type"), "STAFF")
                .toUpperCase(Locale.ROOT);
        String role = "ADMIN".equals(userType) ? "ADMIN" : "STAFF";
        String userRole = "ADMIN".equals(userType) ? "Super Admin" :
                Objects.toString(u.get("user_role"), "Bank User");
        String sysRole = "ADMIN".equals(userType) ? "Admin" :
                Objects.toString(u.get("sys_role"), "Maker");

        String branch = Objects.toString(u.get("branch"), "");
        String challenge = UUID.randomUUID().toString();
        String name = String.join(" ", List.of(
                Objects.toString(u.get("first_name"), ""),
                Objects.toString(u.get("middle_name"), ""),
                Objects.toString(u.get("last_name"), ""))
                .stream().filter(x -> !x.isBlank()).toList());

        if (email.isBlank()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "No registered email address is available for this account. Contact your administrator.");
        }

        List<Instant> recentOtp = db.query(
                "select max(last_sent_at) from public.\"MB008008\" " +
                        "where user_id=? and consumed_at is null and expires_at>now()",
                (rs, n) -> toInstant(rs.getObject(1)), uid);

        if (!recentOtp.isEmpty() && recentOtp.get(0) != null &&
                recentOtp.get(0).plusSeconds(60).isAfter(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "A login OTP was recently sent. Please wait 60 seconds before trying again.");
        }

        String otp = loginOtp.generateOtp();
        Instant expiry = Instant.now().plusSeconds(loginOtp.ttlMinutes() * 60);

        db.update("insert into public.\"MB008008\"" +
                        "(challenge_id,user_id,otp_hash,expires_at,attempts,last_sent_at,consumed_at) " +
                        "values(?,?,?,?,0,now(),null)",
                challenge, uid, loginOtp.hash(otp), Timestamp.from(expiry));

        try {
            loginOtp.send(email, name, otp);
        } catch (RuntimeException ex) {
            db.update("delete from public.\"MB008008\" where challenge_id=?", challenge);
            log.error("Unable to send login OTP for userId={}", uid, ex);
            throw ex;
        }

        pending.put(challenge, new Pending(uid, username, role, userRole, sysRole, branch,
                name, email, Objects.toString(u.get("mobile"), ""),
                u.get("idle_timeout") == null ? null :
                        ((Number) u.get("idle_timeout")).intValue(), expiry));

        return Map.of(
                "otpRequired", true,
                "challengeId", challenge,
                "email", maskEmail(email),
                "expiresInSeconds", loginOtp.ttlMinutes() * 60,
                "message", "Login verification code sent to your registered email address.");
    }

    @PostMapping("/verify-otp")
    public Map<String, Object> verify(@RequestBody Map<String, String> body) {
        String id = body.get("challengeId");
        if (id == null || id.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Challenge ID is required.");
        }

        Pending p = pending.get(id);
        if (p == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "OTP challenge expired. Login again");
        }

        List<Map<String, Object>> otpRows = db.queryForList(
                "select otp_hash,expires_at,attempts,consumed_at " +
                        "from public.\"MB008008\" where challenge_id=? and user_id=?",
                id, p.userId());

        if (otpRows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "OTP challenge expired. Login again");
        }

        Map<String, Object> otpRow = otpRows.get(0);
        if (otpRow.get("consumed_at") != null) {
            throw new ResponseStatusException(HttpStatus.GONE,
                    "This OTP has already been used. Login again.");
        }

        Instant expires = toInstant(otpRow.get("expires_at"));
        if (expires == null || expires.isBefore(Instant.now())) {
            pending.remove(id);
            db.update("delete from public.\"MB008008\" where challenge_id=?", id);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "OTP expired. Please login again.");
        }

        int attempts = ((Number) otpRow.get("attempts")).intValue();
        if (attempts >= 5) {
            pending.remove(id);
            db.update("delete from public.\"MB008008\" where challenge_id=?", id);
            throw new ResponseStatusException(HttpStatus.LOCKED,
                    "Maximum OTP verification attempts exceeded. Please login again.");
        }

        if (!loginOtp.matches(body.get("otp"), Objects.toString(otpRow.get("otp_hash"), ""))) {
            db.update("update public.\"MB008008\" set attempts=attempts+1 " +
                    "where challenge_id=?", id);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "Invalid OTP. You have " + (4 - attempts) + " attempt(s) remaining.");
        }

        int consumed = db.update(
                "update public.\"MB008008\" set consumed_at=now() " +
                        "where challenge_id=? and consumed_at is null", id);

        if (consumed != 1) {
            throw new ResponseStatusException(HttpStatus.GONE,
                    "This OTP has already been used. Login again.");
        }

        db.update("update public.\"MB008006\" set revoked_at=now(), " +
                "revoked_reason='NEW_LOGIN' where user_id=? and revoked_at is null", p.userId());

        String token = jwt.create(p.userId(), p.username(), p.role(), p.branch(),
                p.userRole(), p.sysRole());
        String refreshToken = newRefreshToken();

        db.update("insert into public.\"MB008006\"(user_id,token_hash,expires_at) " +
                        "values(?,?,?)",
                p.userId(), hashRefreshToken(refreshToken),
                Timestamp.from(Instant.now().plusSeconds(Math.max(1, refreshTtlHours) * 3600)));

        db.update("update public.\"MB001001\" set token=?,login_time=now(),logout_time=null," +
                "bad_login=0 where user_id=?", token, p.userId());

        Map<String, Object> user = new LinkedHashMap<>();
        user.put("id", Long.toString(p.userId()));
        user.put("name", p.name());
        user.put("email", p.email());
        user.put("phone", p.phone());
        user.put("role", p.userRole().equalsIgnoreCase("Super Admin") ? "SUPER_ADMIN" :
                p.userRole().equalsIgnoreCase("Bank Admin") ? "BANK_ADMIN" : "BANK_USER");
        user.put("userRole", p.userRole().equalsIgnoreCase("Super Admin") ? "SUPER_ADMIN" :
                p.userRole().equalsIgnoreCase("Bank Admin") ? "BANK_ADMIN" : "BANK_USER");
        user.put("systemRole", p.sysRole());
        user.put("branch", p.branch());
        user.put("loginId", p.username());
        user.put("idleTimeoutMinutes", p.idleTimeout());

        pending.remove(id, p);
        db.update("delete from public.\"MB008008\" where challenge_id=?", id);

        return Map.of("accessToken", token, "refreshToken", refreshToken, "user", user);
    }

    @PostMapping("/resend-otp")
    @Transactional
    public Map<String, Object> resendLoginOtp(@RequestBody Map<String, String> body) {
        String id = Objects.toString(body.get("challengeId"), "");
        if (id.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Challenge ID is required.");
        }

        Pending p = pending.get(id);
        if (p == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "OTP challenge expired. Please login again.");
        }

        List<Map<String, Object>> rows = db.queryForList(
                "select consumed_at,last_sent_at from public.\"MB008008\" " +
                        "where challenge_id=? and user_id=?", id, p.userId());

        if (rows.isEmpty() || rows.get(0).get("consumed_at") != null) {
            throw new ResponseStatusException(HttpStatus.GONE,
                    "OTP challenge is no longer active. Please login again.");
        }

        Instant lastSent = toInstant(rows.get(0).get("last_sent_at"));
        if (lastSent != null && lastSent.plusSeconds(60).isAfter(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Please wait 60 seconds before requesting another OTP.");
        }

        String otp = loginOtp.generateOtp();
        Instant expiry = Instant.now().plusSeconds(loginOtp.ttlMinutes() * 60);

        loginOtp.send(p.email(), p.name(), otp);

        db.update("update public.\"MB008008\" set otp_hash=?,expires_at=?," +
                        "attempts=0,last_sent_at=now() where challenge_id=?",
                loginOtp.hash(otp), Timestamp.from(expiry), id);

        pending.put(id, new Pending(p.userId(), p.username(), p.role(), p.userRole(),
                p.sysRole(), p.branch(), p.name(), p.email(), p.phone(),
                p.idleTimeout(), expiry));

        return Map.of(
                "otpRequired", true,
                "challengeId", id,
                "email", maskEmail(p.email()),
                "expiresInSeconds", loginOtp.ttlMinutes() * 60,
                "message", "A new verification code has been sent to your registered email address.");
    }

    private static Instant toInstant(Object value) {
        if (value instanceof Timestamp timestamp) return timestamp.toInstant();
        if (value instanceof java.time.OffsetDateTime offsetDateTime) return offsetDateTime.toInstant();
        if (value instanceof Instant instant) return instant;
        return null;
    }

    private static String maskEmail(String email) {
        int at = email.indexOf('@');
        if (at <= 0) return "***";
        String local = email.substring(0, at);
        String visible = local.length() <= 2 ? local.substring(0, 1) : local.substring(0, 2);
        return visible + "***" + email.substring(at);
    }

    @PostMapping("/refresh")
    @Transactional
    public Map<String, String> refresh(@RequestBody Map<String, String> body) {
        String supplied = Objects.toString(body.get("refreshToken"), "").trim();
        if (supplied.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Refresh token is required.");
        }

        String oldHash = hashRefreshToken(supplied);
        List<Map<String, Object>> sessions = db.queryForList(
                "select user_id, revoked_reason, revoked_at, (expires_at <= now()) as expired " +
                        "from public.\"MB008006\" where token_hash=? for update",
                oldHash);

        if (sessions.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "Refresh session expired. Please sign in again.");
        }

        Map<String, Object> session = sessions.get(0);
        if (session.get("revoked_at") != null &&
                "NEW_LOGIN".equalsIgnoreCase(Objects.toString(session.get("revoked_reason"), ""))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "You have logged in on another device. This session will be logged out.");
        }

        if (session.get("revoked_at") != null || Boolean.TRUE.equals(session.get("expired"))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "Refresh session expired. Please sign in again.");
        }

        long uid = ((Number) session.get("user_id")).longValue();
        Map<String, Object> u;
        try {
            u = db.queryForMap("select user_name,user_type,user_role,sys_role,branch,status " +
                    "from public.\"MB001001\" where user_id=?", uid);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "User session is no longer available.");
        }

        if (!"ACTIVE".equalsIgnoreCase(Objects.toString(u.get("status"), ""))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "User account is not active.");
        }

        String userType = Objects.toString(u.get("user_type"), "STAFF");
        String role = "ADMIN".equalsIgnoreCase(userType) ? "ADMIN" : "STAFF";
        String userRole = "ADMIN".equalsIgnoreCase(userType) ? "Super Admin" :
                Objects.toString(u.get("user_role"), "Bank User");
        String sysRole = "ADMIN".equalsIgnoreCase(userType) ? "Admin" :
                Objects.toString(u.get("sys_role"), "Maker");
        String username = Objects.toString(u.get("user_name"), "");
        String branch = Objects.toString(u.get("branch"), "");

        String accessToken = jwt.create(uid, username, role, branch, userRole, sysRole);
        String nextRefreshToken = newRefreshToken();

        int revoked = db.update("update public.\"MB008006\" set revoked_at=now(), " +
                "revoked_reason='ROTATED' where token_hash=? and revoked_at is null", oldHash);

        if (revoked != 1) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "Refresh session was already used.");
        }

        db.update("insert into public.\"MB008006\"(user_id,token_hash,expires_at) " +
                        "values(?,?,?)",
                uid, hashRefreshToken(nextRefreshToken),
                Timestamp.from(Instant.now().plusSeconds(Math.max(1, refreshTtlHours) * 3600)));

        db.update("update public.\"MB001001\" set token=? where user_id=?", accessToken, uid);

        return Map.of("accessToken", accessToken, "refreshToken", nextRefreshToken);
    }

    @PostMapping("/logout")
    public Map<String, String> logout(org.springframework.security.core.Authentication auth,
                                      HttpServletRequest request) {
        if (auth != null) {
            long uid = Long.parseLong(auth.getName());
            String header = request.getHeader("Authorization");
            String accessToken = header != null && header.startsWith("Bearer ")
                    ? header.substring(7).trim() : "";

            int cleared = db.update("update public.\"MB001001\" set token=null,logout_time=now() " +
                    "where user_id=? and token=?", uid, accessToken);

            if (cleared == 1) {
                db.update("update public.\"MB008006\" set revoked_at=now(), " +
                        "revoked_reason='LOGOUT' where user_id=? and revoked_at is null", uid);
            }
        }
        return Map.of("message", "Logged out");
    }

    @GetMapping("/profile")
    public Map<String, Object> profile(org.springframework.security.core.Authentication auth) {
        Map<String, Object> r = db.queryForMap(
                "select u.user_id,u.user_name,u.full_name,u.first_name,u.middle_name,u.last_name,u.emp_no," +
                        "u.designation,u.dob,u.user_role,u.user_type,u.sys_role,u.branch," +
                        "coalesce(b.branch_name,u.branch) as branch_name,u.email,u.mobile,u.status," +
                        "u.multi_branch,u.idle_timeout,u.login_time,u.logout_time " +
                        "from public.\"MB001001\" u left join public.\"MB002002\" b on b.branch_code=u.branch where u.user_id=?",
                Long.parseLong(auth.getName()));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", Objects.toString(r.get("user_id")));
        out.put("fullName", Objects.toString(r.get("full_name"), ""));
        out.put("firstName", Objects.toString(r.get("first_name"), ""));
        out.put("middleName", Objects.toString(r.get("middle_name"), ""));
        out.put("lastName", Objects.toString(r.get("last_name"), ""));
        out.put("employeeId", Objects.toString(r.get("emp_no"), ""));
        out.put("userName", Objects.toString(r.get("user_name"), ""));
        out.put("email", Objects.toString(r.get("email"), ""));
        out.put("mobile", Objects.toString(r.get("mobile"), ""));
        out.put("dateOfBirth", r.get("dob") == null ? "" : r.get("dob").toString());
        out.put("gender", "");
        out.put("accountState", Objects.toString(r.get("status"), ""));
        out.put("designation", Objects.toString(r.get("designation"), ""));
        out.put("userRole", "ADMIN".equalsIgnoreCase(Objects.toString(r.get("user_type"), ""))
                ? "SUPER_ADMIN"
                : Objects.toString(r.get("user_role"), "Bank User").toLowerCase(Locale.ROOT)
                .contains("admin") ? "BANK_ADMIN" : "BANK_USER");
        out.put("systemRole", Objects.toString(r.get("sys_role"), ""));
        out.put("loginBranch", Objects.toString(r.get("branch"), ""));
        out.put("branchId", Objects.toString(r.get("branch"), ""));
        out.put("branchName", Objects.toString(r.get("branch_name"), Objects.toString(r.get("branch"), "")));
        out.put("allowMultiBranch", Boolean.TRUE.equals(r.get("multi_branch")));
        out.put("allowLoginOnHolidays", false);
        out.put("permittedLoginTime", "");
        out.put("permittedLogoutTime", "");
        out.put("lastLoginDate", datePart(r.get("login_time")));
        out.put("lastLoginTime", timePart(r.get("login_time")));
        out.put("sessionTimeoutSeconds", r.get("idle_timeout") == null
                ? 1800 : ((Number) r.get("idle_timeout")).intValue());
        out.put("organizationName", "Allianza");
        out.put("organizationCode", "ALLIANZA");
        return out;
    }

    @PutMapping("/profile")
    public Map<String, Object> updateProfile(@RequestBody Map<String, String> body,
                                             org.springframework.security.core.Authentication auth) {
        String email = Objects.toString(body.get("email"), "").trim();
        String mobile = Objects.toString(body.get("mobile"), "").trim();

        if (!email.matches("^[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}$")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a valid email address.");
        }
        if (!mobile.matches("^[6-9][0-9]{9}$")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Enter a valid 10-digit mobile number.");
        }

        db.update("update public.\"MB001001\" set email=?,mobile=?,modified_by=?,modified_on=now() " +
                        "where user_id=?",
                email, mobile, Long.parseLong(auth.getName()), Long.parseLong(auth.getName()));
        return profile(auth);
    }

    @PostMapping("/change-password/request-otp")
    public Map<String, String> requestPasswordChange(@RequestBody Map<String, String> body,
                                                     org.springframework.security.core.Authentication auth) {
        long uid = Long.parseLong(auth.getName());
        String oldPassword = body.get("oldPassword");
        String newPassword = body.get("newPassword");

        if (newPassword == null || newPassword.length() < 8 ||
                !newPassword.matches(".*[A-Z].*") || !newPassword.matches(".*[a-z].*") ||
                !newPassword.matches(".*[0-9].*") || !newPassword.matches(".*[^A-Za-z0-9].*")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "New password must contain at least 8 characters, uppercase, lowercase, a number and a special character.");
        }

        List<String> hashes = db.query(
                "select password_hash from public.\"MB001002\" " +
                        "where user_id=? order by password_changed_at desc limit 1",
                (rs, n) -> rs.getString(1), uid);

        if (hashes.isEmpty() || oldPassword == null ||
                !passwords.matches(oldPassword, hashes.get(0))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Current password is incorrect.");
        }
        if (passwords.matches(newPassword, hashes.get(0))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "New password must be different from the current password.");
        }

        passwordChanges.put(uid, new PasswordChange(passwords.encode(newPassword),
                Instant.now().plusSeconds(otpTtl * 60)));
        return Map.of("message", "OTP verification required.");
    }

    @PostMapping("/change-password/verify-otp")
    @Transactional
    public Map<String, String> verifyPasswordChange(@RequestBody Map<String, String> body,
                                                    org.springframework.security.core.Authentication auth) {
        long uid = Long.parseLong(auth.getName());
        PasswordChange change = passwordChanges.get(uid);

        if (change == null || change.expires().isBefore(Instant.now())) {
            passwordChanges.remove(uid);
            throw new ResponseStatusException(HttpStatus.GONE,
                    "Password change request expired. Start again.");
        }

        if (otpValue == null || otpValue.isBlank() ||
                !Objects.equals(otpValue, body.get("otp"))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "Password-change OTP is not configured or is invalid.");
        }

        db.update("insert into public.\"MB001002\" " +
                        "(user_id,password_hash,must_reset,created_by) values(?,?,false,?)",
                uid, change.encodedPassword(), uid);
        db.update("update public.\"MB001001\" set bad_login=0,modified_by=?,modified_on=now() " +
                "where user_id=?", uid, uid);

        passwordChanges.remove(uid);
        return Map.of("message", "Password changed successfully.");
    }

    private static String newRefreshToken() {
        byte[] bytes = new byte[48];
        REFRESH_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String hashRefreshToken(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("Unable to hash refresh token", e);
        }
    }

    private static String datePart(Object value) {
        if (value instanceof Timestamp t) {
            return t.toLocalDateTime().toLocalDate().toString();
        }
        return "";
    }

    private static String timePart(Object value) {
        if (value instanceof Timestamp t) {
            return t.toLocalDateTime().toLocalTime()
                    .format(DateTimeFormatter.ofPattern("HH:mm:ss"));
        }
        return "";
    }
}
