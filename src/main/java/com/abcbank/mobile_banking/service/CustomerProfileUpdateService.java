
package com.abcbank.mobile_banking.service;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.abcbank.mobile_banking.dto.request.CustomerProfileUpdateRequest;

@Service
public class CustomerProfileUpdateService {

    private final JdbcTemplate jdbc;
    private final CustomerIdentityResolver identities;

    public CustomerProfileUpdateService(
            JdbcTemplate jdbc,
            CustomerIdentityResolver identities) {

        this.jdbc = jdbc;
        this.identities = identities;
    }

    @Transactional
    public Map<String, Object> update(
            String principal,
            CustomerProfileUpdateRequest request) {

        var identity = identities.resolve(principal);

        String gender = normalizeGender(request.gender());

        // Validate state using state master.
        String state;

        try {
            state = jdbc.queryForObject(
                """
                SELECT state_name
                FROM public."MB010004"
                WHERE lower(state_name) = lower(?)
                  AND is_active = true
                """,
                String.class,
                request.state().trim()
            );

        } catch (EmptyResultDataAccessException ex) {

            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Select a valid state from the state master."
            );
        }

        // Fetch existing customer profile for audit.
        Map<String, Object> old = null;

        try {
            old = jdbc.queryForMap(
                """
                SELECT *
                FROM public."MB001010"
                WHERE customer_no = ?
                FOR UPDATE
                """,
                identity.customerNo()
            );

        } catch (EmptyResultDataAccessException ignored) {
            // First-time profile update.
        }

        // Update user master MB001001.
        int userUpdated = jdbc.update(
            """
            UPDATE public."MB001001"
            SET
                title = COALESCE(?, title),
                first_name = COALESCE(?, first_name),
                middle_name = COALESCE(?, middle_name),
                last_name = COALESCE(?, last_name),
                dob = COALESCE(?, dob),
                email = COALESCE(?, email),
                designation = COALESCE(?, designation)
            WHERE user_id = ?
              AND customer_no = ?
              AND user_type = 'CU'
            """,

            blankToNull(request.title()),
            blankToNull(request.firstName()),
            blankToNull(request.middleName()),
            blankToNull(request.lastName()),
            request.dob(),
            blankToNull(request.email()),
            blankToNull(request.designation()),
            identity.userId(),
            identity.customerNo()
        );

        if (userUpdated == 0) {
            throw new ResponseStatusException(
                HttpStatus.NOT_FOUND,
                "Customer user record not found."
            );
        }

        // Insert or update customer profile MB001010.
        jdbc.update(
            """
            INSERT INTO public."MB001010"
            (
                customer_no,
                gender,
                address,
                city,
                state,
                pincode,
                alternative_mobile,
                permanent_address_line1,
                permanent_address_line2,
                communication_address_line1,
                communication_address_line2,
                occupation,
                employer_company_name,
                annual_income_range,
                marital_status,
                modified_by,
                modified_on
            )
            VALUES (
                ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now()
            )

            ON CONFLICT(customer_no)
            DO UPDATE SET
                gender = EXCLUDED.gender,
                address = EXCLUDED.address,
                city = EXCLUDED.city,
                state = EXCLUDED.state,
                pincode = EXCLUDED.pincode,

                alternative_mobile = COALESCE(
                    EXCLUDED.alternative_mobile,
                    public."MB001010".alternative_mobile
                ),

                permanent_address_line1 = COALESCE(
                    EXCLUDED.permanent_address_line1,
                    public."MB001010".permanent_address_line1
                ),

                permanent_address_line2 = COALESCE(
                    EXCLUDED.permanent_address_line2,
                    public."MB001010".permanent_address_line2
                ),

                communication_address_line1 = COALESCE(
                    EXCLUDED.communication_address_line1,
                    public."MB001010".communication_address_line1
                ),

                communication_address_line2 = COALESCE(
                    EXCLUDED.communication_address_line2,
                    public."MB001010".communication_address_line2
                ),

                occupation = COALESCE(
                    EXCLUDED.occupation,
                    public."MB001010".occupation
                ),

                employer_company_name = COALESCE(
                    EXCLUDED.employer_company_name,
                    public."MB001010".employer_company_name
                ),

                annual_income_range = COALESCE(
                    EXCLUDED.annual_income_range,
                    public."MB001010".annual_income_range
                ),

                marital_status = COALESCE(
                    EXCLUDED.marital_status,
                    public."MB001010".marital_status
                ),

                modified_by = EXCLUDED.modified_by,
                modified_on = now()
            """,

            identity.customerNo(),
            gender,
            request.address().trim(),
            request.city().trim(),
            state,
            request.pincode(),

            blankToNull(request.alternateMobileNumber()),

            blankToNull(request.permanentAddressLine1()),
            blankToNull(request.permanentAddressLine2()),

            blankToNull(request.communicationAddressLine1()),
            blankToNull(request.communicationAddressLine2()),

            blankToNull(request.occupation()),
            blankToNull(request.employerCompanyName()),
            blankToNull(request.annualIncomeRange()),
            blankToNull(request.maritalStatus()),

            identity.userId()
        );

        // Fetch updated profile values for audit.
        Map<String, Object> updatedProfile = jdbc.queryForMap(
            """
            SELECT
                gender,
                address,
                city,
                state,
                pincode,
                alternative_mobile,
                permanent_address_line1,
                permanent_address_line2,
                communication_address_line1,
                communication_address_line2,
                occupation,
                employer_company_name,
                annual_income_range,
                marital_status
            FROM public."MB001010"
            WHERE customer_no = ?
            """,
            identity.customerNo()
        );

        // Maintain existing audit history in MB001011.
        jdbc.update(
            """
            INSERT INTO public."MB001011"
            (
                customer_no,
                old_values,
                new_values,
                changed_by
            )
            VALUES (
                ?,
                ?::jsonb,
                jsonb_build_object(
                    'gender', ?,
                    'address', ?,
                    'city', ?,
                    'state', ?,
                    'pincode', ?,
                    'alternative_mobile', ?,
                    'permanent_address_line1', ?,
                    'permanent_address_line2', ?,
                    'communication_address_line1', ?,
                    'communication_address_line2', ?,
                    'occupation', ?,
                    'employer_company_name', ?,
                    'annual_income_range', ?,
                    'marital_status', ?
                ),
                ?
            )
            """,

            identity.customerNo(),

            old == null
                ? "{}"
                : buildOldAuditJson(old),

            updatedProfile.get("gender"),
            updatedProfile.get("address"),
            updatedProfile.get("city"),
            updatedProfile.get("state"),
            updatedProfile.get("pincode"),
            updatedProfile.get("alternative_mobile"),
            updatedProfile.get("permanent_address_line1"),
            updatedProfile.get("permanent_address_line2"),
            updatedProfile.get("communication_address_line1"),
            updatedProfile.get("communication_address_line2"),
            updatedProfile.get("occupation"),
            updatedProfile.get("employer_company_name"),
            updatedProfile.get("annual_income_range"),
            updatedProfile.get("marital_status"),

            identity.userId()
        );

        // Fetch updated user master values.
        Map<String, Object> user = jdbc.queryForMap(
            """
            SELECT
                title,
                first_name,
                middle_name,
                last_name,
                dob,
                email,
                designation
            FROM public."MB001001"
            WHERE user_id = ?
            """,
            identity.userId()
        );

        // Return complete profile response.
        Map<String, Object> response = new LinkedHashMap<>();

        response.put("status", "UPDATED");

        response.put("customerId", identity.customerNo());

        response.put("title", user.get("title"));
        response.put("firstName", user.get("first_name"));
        response.put("middleName", user.get("middle_name"));
        response.put("lastName", user.get("last_name"));
        response.put("dob", user.get("dob"));
        response.put("email", user.get("email"));
        response.put("designation", user.get("designation"));

        response.put("gender", updatedProfile.get("gender"));
        response.put("address", updatedProfile.get("address"));

        response.put(
            "permanentAddressLine1",
            updatedProfile.get("permanent_address_line1")
        );

        response.put(
            "permanentAddressLine2",
            updatedProfile.get("permanent_address_line2")
        );

        response.put(
            "communicationAddressLine1",
            updatedProfile.get("communication_address_line1")
        );

        response.put(
            "communicationAddressLine2",
            updatedProfile.get("communication_address_line2")
        );

        response.put("city", updatedProfile.get("city"));
        response.put("state", updatedProfile.get("state"));
        response.put("pincode", updatedProfile.get("pincode"));

        response.put(
            "alternateMobileNumber",
            updatedProfile.get("alternative_mobile")
        );

        response.put("occupation", updatedProfile.get("occupation"));

        response.put(
            "employerCompanyName",
            updatedProfile.get("employer_company_name")
        );

        response.put(
            "annualIncomeRange",
            updatedProfile.get("annual_income_range")
        );

        response.put(
            "maritalStatus",
            updatedProfile.get("marital_status")
        );

        return response;
    }

    private static String buildOldAuditJson(Map<String, Object> old) {

        return """
            {
              "gender": %s,
              "address": %s,
              "city": %s,
              "state": %s,
              "pincode": %s,
              "alternative_mobile": %s,
              "permanent_address_line1": %s,
              "permanent_address_line2": %s,
              "communication_address_line1": %s,
              "communication_address_line2": %s,
              "occupation": %s,
              "employer_company_name": %s,
              "annual_income_range": %s,
              "marital_status": %s
            }
            """.formatted(
                jsonValue(old.get("gender")),
                jsonValue(old.get("address")),
                jsonValue(old.get("city")),
                jsonValue(old.get("state")),
                jsonValue(old.get("pincode")),
                jsonValue(old.get("alternative_mobile")),
                jsonValue(old.get("permanent_address_line1")),
                jsonValue(old.get("permanent_address_line2")),
                jsonValue(old.get("communication_address_line1")),
                jsonValue(old.get("communication_address_line2")),
                jsonValue(old.get("occupation")),
                jsonValue(old.get("employer_company_name")),
                jsonValue(old.get("annual_income_range")),
                jsonValue(old.get("marital_status"))
            );
    }

    private static String jsonValue(Object value) {

        if (value == null) {
            return "null";
        }

        String escaped = value.toString()
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r");

        return "\"" + escaped + "\"";
    }

    private static String blankToNull(String value) {

        return value == null || value.isBlank()
            ? null
            : value.trim();
    }

    private static String normalizeGender(String gender) {

        if (gender == null || gender.isBlank()) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Gender is required."
            );
        }

        return switch (gender.trim().toLowerCase()) {

            case "female" -> "Female";

            case "male" -> "Male";

            case "other" -> "Other";

            default -> throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Gender must be Female, Male or Other."
            );
        };
    }
}
