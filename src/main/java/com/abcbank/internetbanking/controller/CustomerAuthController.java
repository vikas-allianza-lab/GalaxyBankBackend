package com.abcbank.internetbanking.controller;

import com.abcbank.internetbanking.security.CustomerJwtService;
import com.abcbank.internetbanking.service.CustomerEmailOtpService;
import com.abcbank.internetbanking.config.InternetBankingPaths;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

/** Customer-only Internet Banking authentication. Existing staff /auth endpoints are untouched. */
@RestController
@RequestMapping(InternetBankingPaths.AUTH_ROOT)
public class CustomerAuthController {
    private final JdbcTemplate db;
    private final PasswordEncoder passwords;
    private final CustomerJwtService jwt;
    private final CustomerEmailOtpService otpService;


    public CustomerAuthController(JdbcTemplate db,
            @org.springframework.beans.factory.annotation.Qualifier("internetBankingPasswordEncoder") PasswordEncoder passwords,
            CustomerJwtService jwt, CustomerEmailOtpService otpService) {
        this.db = db;
        this.passwords = passwords;
        this.jwt = jwt;
        this.otpService = otpService;
    }

    @PostMapping("/login")
    public Map<String, Object> login(@RequestBody Map<String, String> body) {
        String corporateId = clean(body.get("corporateId"));
        String loginId = clean(body.get("userId"));
        String password = body.get("password");
        if (corporateId.isBlank() || loginId.isBlank() || password == null || password.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Corporate ID, User ID and password are required.");
        }

        List<Map<String, Object>> rows = db.queryForList(
            "select user_id,customer_no,user_name,user_type,status,branch,email,mobile,first_name,middle_name,last_name,full_name,account_no,idle_timeout,bad_login " +
            "from public.\"MB001001\" where lower(user_name)=lower(?) or lower(coalesce(customer_no,''))=lower(?) order by user_id desc",
            loginId, loginId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid customer ID or password.");
        Map<String, Object> customer = rows.get(0);
        String userType = clean(customer.get("user_type")).toUpperCase(Locale.ROOT);
        if (!(userType.equals("CU") || userType.equals("CUSTOMER"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This login is only available to Internet Banking customers.");
        }
        if (!"ACTIVE".equalsIgnoreCase(clean(customer.get("status")))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Customer account is not active. Please contact your bank.");
        }
        String branch = clean(customer.get("branch"));
        if (branch.isBlank() || !(branch.equalsIgnoreCase(corporateId) || branch.toUpperCase(Locale.ROOT).startsWith(corporateId.toUpperCase(Locale.ROOT)))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Corporate ID does not match this customer account.");
        }
        int failed = customer.get("bad_login") instanceof Number n ? n.intValue() : 0;
        if (failed >= 5) throw new ResponseStatusException(HttpStatus.LOCKED, "Customer login is locked. Please contact your bank.");

        long userId = ((Number) customer.get("user_id")).longValue();
        List<String> hashes = db.query("select password_hash from public.\"MB001002\" where user_id=? order by password_changed_at desc limit 1",
                (rs, n) -> rs.getString(1), userId);
        if (hashes.isEmpty() || !passwords.matches(password, hashes.get(0))) {
            db.update("update public.\"MB001001\" set bad_login=coalesce(bad_login,0)+1 where user_id=?", userId);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid customer ID or password.");
        }
        db.update("update public.\"MB001001\" set bad_login=0 where user_id=?", userId);
        String email = clean(customer.get("email"));
        if (email.isBlank()) throw new ResponseStatusException(HttpStatus.CONFLICT, "No registered email address is available. Please contact your bank.");

        ensureOtpTable();
        Timestamp lastSentTimestamp = db.queryForObject(
                "select max(last_sent_at) from public.\"MB008008\" where user_id=? and consumed_at is null and expires_at>now()",
                Timestamp.class, userId);
        Instant lastSent = lastSentTimestamp == null ? null : lastSentTimestamp.toInstant();
        if (lastSent != null && lastSent.plusSeconds(60).isAfter(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "An OTP was recently sent. Please wait 60 seconds.");
        }
        String challengeId = UUID.randomUUID().toString();
        String code = otpService.generateOtp();
        Instant expiry = Instant.now().plusSeconds(otpService.ttlMinutes() * 60);
        db.update("insert into public.\"MB008008\"(challenge_id,user_id,otp_hash,expires_at,attempts,last_sent_at,consumed_at) values(?,?,?,?,0,now(),null)",
                challengeId, userId, otpService.hash(code), Timestamp.from(expiry));
        String fullName = firstNonBlank(clean(customer.get("full_name")),
                String.join(" ", List.of(clean(customer.get("first_name")), clean(customer.get("middle_name")), clean(customer.get("last_name"))).stream().filter(s -> !s.isBlank()).toList()));
        try { otpService.send(email, fullName, code); }
        catch (RuntimeException ex) { db.update("delete from public.\"MB008008\" where challenge_id=?", challengeId); throw ex; }

        return Map.of("success", true, "otpRequired", true, "challengeId", challengeId,
                "email", maskEmail(email), "expiresInSeconds", otpService.ttlMinutes() * 60,
                "message", "Verification code sent to your registered email address.");
    }

    @PostMapping("/verify-otp")
    @Transactional
    public Map<String, Object> verifyOtp(@RequestBody Map<String, String> body) {
        String challengeId = clean(body.get("challengeId"));
        String suppliedOtp = clean(body.get("otp"));
        if (challengeId.isBlank() || !suppliedOtp.matches("[0-9]{6}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A valid challenge ID and six-digit OTP are required.");
        }
        List<Map<String, Object>> challenges = db.queryForList(
                "select o.user_id,o.otp_hash,o.expires_at,o.attempts,o.consumed_at,u.customer_no,u.user_name,u.branch,u.email,u.mobile,u.first_name,u.middle_name,u.last_name,u.full_name,u.account_no,u.idle_timeout,u.status,u.user_type " +
                "from public.\"MB008008\" o join public.\"MB001001\" u on u.user_id=o.user_id where o.challenge_id=? for update of o", challengeId);
        if (challenges.isEmpty()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "OTP challenge expired. Please login again.");
        Map<String, Object> c = challenges.get(0);
        if (c.get("consumed_at") != null) throw new ResponseStatusException(HttpStatus.GONE, "This OTP has already been used.");
        Instant expiresAt = toInstant(c.get("expires_at"));
        if (expiresAt == null || expiresAt.isBefore(Instant.now())) {
            db.update("delete from public.\"MB008008\" where challenge_id=?", challengeId);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "OTP expired. Please login again.");
        }
        int attempts = ((Number)c.get("attempts")).intValue();
        if (attempts >= 5) throw new ResponseStatusException(HttpStatus.LOCKED, "Maximum OTP attempts exceeded. Please login again.");
        if (!otpService.matches(suppliedOtp, clean(c.get("otp_hash")))) {
            db.update("update public.\"MB008008\" set attempts=attempts+1 where challenge_id=?", challengeId);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid OTP. " + (4-attempts) + " attempt(s) remaining.");
        }
        if (!"ACTIVE".equalsIgnoreCase(clean(c.get("status"))) || !(clean(c.get("user_type")).equalsIgnoreCase("CU") || clean(c.get("user_type")).equalsIgnoreCase("CUSTOMER"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Customer account is not eligible for Internet Banking.");
        }
        int consumed = db.update("update public.\"MB008008\" set consumed_at=now() where challenge_id=? and consumed_at is null", challengeId);
        if (consumed != 1) throw new ResponseStatusException(HttpStatus.GONE, "OTP has already been used.");

        long userId = ((Number)c.get("user_id")).longValue();
        String loginId = firstNonBlank(clean(c.get("user_name")), clean(c.get("customer_no")));
        String branch = clean(c.get("branch"));
        String token = jwt.create(userId, loginId, branch);
        db.update("update public.\"MB001001\" set token=?,login_time=now(),logout_time=null,bad_login=0 where user_id=?", token, userId);
        db.update("delete from public.\"MB008008\" where challenge_id=?", challengeId);

        String name = firstNonBlank(clean(c.get("full_name")), String.join(" ", List.of(clean(c.get("first_name")),clean(c.get("middle_name")),clean(c.get("last_name"))).stream().filter(s -> !s.isBlank()).toList()));
        int idleTimeout = c.get("idle_timeout") instanceof Number n && n.intValue() > 0 ? n.intValue() : 15;
        Map<String,Object> user = new LinkedHashMap<>();
        user.put("id", Long.toString(userId)); user.put("customerNo", clean(c.get("customer_no")));
        user.put("name", name); user.put("email", clean(c.get("email"))); user.put("loginId", loginId);
        user.put("accountNo", clean(c.get("account_no"))); user.put("branch", branch);
        user.put("idleTimeoutMinutes", idleTimeout); user.put("userType", "CUSTOMER");
        return Map.of("success", true, "accessToken", token, "user", user);
    }

    @PostMapping("/resend-otp")
    @Transactional
    public Map<String,Object> resendOtp(@RequestBody Map<String,String> body) {
        String challengeId = clean(body.get("challengeId"));
        List<Map<String,Object>> rows = db.queryForList("select o.user_id,o.consumed_at,o.last_sent_at,u.email,u.full_name,u.first_name,u.middle_name,u.last_name,u.status,u.user_type from public.\"MB008008\" o join public.\"MB001001\" u on u.user_id=o.user_id where o.challenge_id=?", challengeId);
        if (rows.isEmpty() || rows.get(0).get("consumed_at") != null) throw new ResponseStatusException(HttpStatus.GONE,"OTP challenge is no longer active. Please login again.");
        Map<String,Object> r=rows.get(0);
        Instant last=toInstant(r.get("last_sent_at"));
        if(last!=null && last.plusSeconds(60).isAfter(Instant.now())) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Please wait 60 seconds before requesting another OTP.");
        String email=clean(r.get("email")); String code=otpService.generateOtp();
        db.update("update public.\"MB008008\" set otp_hash=?,expires_at=?,attempts=0,last_sent_at=now() where challenge_id=?",otpService.hash(code),Timestamp.from(Instant.now().plusSeconds(otpService.ttlMinutes()*60)),challengeId);
        String name=firstNonBlank(clean(r.get("full_name")),clean(r.get("first_name")));
        otpService.send(email,name,code);
        return Map.of("success",true,"challengeId",challengeId,"email",maskEmail(email),"expiresInSeconds",otpService.ttlMinutes()*60,"message","A new OTP has been sent.");
    }

    @GetMapping("/profile")
    public Map<String, Object> profile(org.springframework.security.core.Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Customer session is not authenticated.");
        }
        long userId = Long.parseLong(authentication.getName());
        List<Map<String, Object>> rows = db.queryForList(
                "select user_id,customer_no,user_name,email,branch,first_name,middle_name,last_name,full_name,account_no,idle_timeout " +
                "from public.\"MB001001\" where user_id=? and upper(status)='ACTIVE' and upper(user_type) in ('CU','CUSTOMER')",
                userId);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Customer account is no longer active.");
        }
        Map<String, Object> r = rows.get(0);
        String name = firstNonBlank(clean(r.get("full_name")),
                String.join(" ", List.of(clean(r.get("first_name")), clean(r.get("middle_name")), clean(r.get("last_name")))
                        .stream().filter(value -> !value.isBlank()).toList()));
        int idleTimeout = r.get("idle_timeout") instanceof Number n && n.intValue() > 0 ? n.intValue() : 15;
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("id", Long.toString(userId));
        user.put("customerNo", clean(r.get("customer_no")));
        user.put("name", name);
        user.put("email", clean(r.get("email")));
        user.put("loginId", firstNonBlank(clean(r.get("user_name")), clean(r.get("customer_no"))));
        user.put("accountNo", clean(r.get("account_no")));
        user.put("branch", clean(r.get("branch")));
        user.put("idleTimeoutMinutes", idleTimeout);
        user.put("userType", "CUSTOMER");
        return Map.of("success", true, "user", user);
    }

    @PostMapping("/logout")
    public Map<String,Object> logout(org.springframework.security.core.Authentication authentication) {
        if (authentication != null && authentication.isAuthenticated()) {
            long userId=Long.parseLong(authentication.getName());
            db.update("update public.\"MB001001\" set token=null,logout_time=now() where user_id=? and upper(user_type) in ('CU','CUSTOMER')",userId);
        }
        return Map.of("success",true,"message","Customer session closed.");
    }

    private void ensureOtpTable() {
        db.execute("create table if not exists public.\"MB008008\" (challenge_id varchar(36) primary key,user_id bigint not null,otp_hash varchar(100) not null,expires_at timestamptz not null,attempts integer not null default 0,last_sent_at timestamptz not null default now(),consumed_at timestamptz,created_at timestamptz not null default now())");
        db.execute("create index if not exists idx_customer_login_otp_user on public.\"MB008008\"(user_id)");
    }
    private static Instant toInstant(Object value) {
        if (value instanceof Timestamp timestamp) return timestamp.toInstant();
        if (value instanceof java.time.OffsetDateTime offsetDateTime) return offsetDateTime.toInstant();
        if (value instanceof Instant instant) return instant;
        return null;
    }
    private static String clean(Object value) { return value == null ? "" : value.toString().trim(); }
    private static String firstNonBlank(String a,String b) { return a == null || a.isBlank() ? b : a; }
    private static String maskEmail(String email) { int at=email.indexOf('@'); if(at<1)return "***"; return email.substring(0,Math.min(2,at))+"***"+email.substring(at); }
}
