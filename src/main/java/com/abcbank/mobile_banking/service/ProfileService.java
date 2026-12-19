
package com.abcbank.mobile_banking.service;

import java.time.LocalDate;
import java.time.Period;
import java.util.Map;

import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.abcbank.mobile_banking.dto.request.UpdateProfileRequest;
import com.abcbank.mobile_banking.dto.response.ProfileResponse;

@Service
public class ProfileService {

    private final JdbcTemplate jdbc;

    public ProfileService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // GET PROFILE
    @Transactional(readOnly = true)
    public ProfileResponse get(String customerId) {
        return map(load(customerId, false));
    }

    // UPDATE PROFILE
    @Transactional
    public ProfileResponse update(
            String customerId,
            UpdateProfileRequest req) {

        Map<String, Object> cur = load(customerId, true);

        String title = pick(req.title(), str(cur, "title"));
        String firstName = pick(req.firstName(), str(cur, "first_name"));
        String middleName = pick(req.middleName(), str(cur, "middle_name"));
        String lastName = pick(req.lastName(), str(cur, "last_name"));

        LocalDate dob = req.dob() != null
                ? req.dob()
                : (cur.get("dob") == null
                    ? null
                    : ((java.sql.Date) cur.get("dob")).toLocalDate());

        if (firstName == null || firstName.isBlank()) {
            throw new IllegalArgumentException("First name is required.");
        }

        if (dob != null &&
                Period.between(dob, LocalDate.now()).getYears() < 18) {
            throw new IllegalArgumentException(
                    "You must be at least 18 years old.");
        }

        jdbc.update("""
            UPDATE public."MB001001"
               SET title = ?,
                   first_name = ?,
                   middle_name = NULLIF(?, ''),
                   last_name = NULLIF(?, ''),
                   dob = ?,
                   modified_by = user_name
             WHERE user_id = ?
            """,
            title,
            firstName.trim(),
            blankToNull(middleName),
            blankToNull(lastName),
            dob,
            cur.get("user_id")
        );

        return map(load(customerId, false));
    }

    // FETCH CUSTOMER PROFILE FROM USER MASTER AND CUSTOMER PROFILE TABLES
    private Map<String, Object> load(
            String customerId,
            boolean forUpdate) {

        if (customerId == null || customerId.isBlank()) {
            throw new IllegalArgumentException(
                    "Invalid customer authentication.");
        }

        try {
            return jdbc.queryForMap("""
                SELECT
                    u.user_id,
                    u.customer_no,
                    u.title,
                    u.first_name,
                    u.middle_name,
                    u.last_name,
                    u.full_name,
                    u.disp_name,
                    u.dob,
                    u.email,
                    u.designation,

                    cr.registered_mobile AS mobile,

                    (u.verified_by IS NOT NULL) AS kyc_verified,

                    cp.gender,
                    cp.address,
                    cp.permanent_address_line1,
                    cp.permanent_address_line2,
                    cp.communication_address_line1,
                    cp.communication_address_line2,
                    cp.pincode,
                    cp.city,
                    cp.state,
                    cp.alternative_mobile AS alternate_mobile_number,
                    cp.occupation,
                    cp.employer_company_name,
                    cp.annual_income_range,
                    cp.marital_status

                FROM public."MB001001" u

                JOIN public."MB001004" cr
                  ON cr.customer_id = u.customer_no

                LEFT JOIN public."MB001010" cp
                  ON cp.customer_no = u.customer_no

                WHERE u.customer_no = ?
                  AND u.user_type = 'CU'
                  AND u.status = 'ACTIVE'
                """ + (forUpdate ? " FOR UPDATE OF u" : ""),
                customerId);

        } catch (EmptyResultDataAccessException ex) {
            throw new IllegalArgumentException(
                    "Active customer profile not found.");
        }
    }

    // MAP DATABASE VALUES TO RESPONSE
    private ProfileResponse map(Map<String, Object> r) {

        Object dobValue = r.get("dob");

        return new ProfileResponse(
                str(r, "customer_no"),
                str(r, "title"),
                str(r, "first_name"),
                str(r, "middle_name"),
                str(r, "last_name"),
                str(r, "full_name"),
                str(r, "disp_name"),

                dobValue == null
                        ? null
                        : ((java.sql.Date) dobValue).toLocalDate(),

                str(r, "mobile"),
                str(r, "email"),

                Boolean.TRUE.equals(r.get("kyc_verified"))
                        ? "Verified"
                        : "Pending",

                // Customer profile
                str(r, "gender"),
                str(r, "address"),

                // Permanent address
                str(r, "permanent_address_line1"),
                str(r, "permanent_address_line2"),

                // Communication address
                str(r, "communication_address_line1"),
                str(r, "communication_address_line2"),

                // Location
                str(r, "pincode"),
                str(r, "city"),
                str(r, "state"),

                // Alternate mobile
                str(r, "alternate_mobile_number"),

                // Employment details
                str(r, "occupation"),
                str(r, "employer_company_name"),
                str(r, "designation"),
                str(r, "annual_income_range"),
                str(r, "marital_status")
        );
    }

    private static String str(Map<String, Object> map, String key) {
        Object value = map.get(key);
        return value == null ? null : value.toString();
    }

    private static String pick(String incoming, String current) {
        return incoming != null ? incoming.trim() : current;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank()
                ? null
                : value.trim();
    }
}
