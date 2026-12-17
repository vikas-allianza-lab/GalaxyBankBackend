package com.abcbank.mobile_banking.repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;

import com.abcbank.mobile_banking.dto.response.BeneficiaryResponse;

@Repository
public class BeneficiaryRepository {

    private final JdbcTemplate jdbc;

    private static final int MAX_OTP_ATTEMPTS = 3;

    public BeneficiaryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // JWT principal lookup
    public Map<String, Object> customerByPrincipal(String principal) {

        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT user_id, customer_no
            FROM public."MB001001"
            WHERE status = 'ACTIVE'
              AND user_type = 'CU'
              AND (
                    customer_no = ?
                    OR user_id::text = ?
              )
            """, principal, principal);

        if (rows.isEmpty()) {
            throw new IllegalArgumentException(
                    "Active customer was not found for this login");
        }

        return rows.get(0);
    }

    // Get customer's registered email address
    // This email will receive beneficiary verification OTP.
    public String findCustomerRegisteredEmail(String customerNo) {

        List<String> emails = jdbc.query("""
            SELECT email
            FROM public."MB001001"
            WHERE customer_no = ?
              AND user_type = 'CU'
              AND status = 'ACTIVE'
              AND email IS NOT NULL
              AND TRIM(email) <> ''
            ORDER BY user_id DESC
            LIMIT 1
            """,
            (rs, rowNum) -> rs.getString("email"),
            customerNo
        );

        if (emails.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Customer registered email address not found");
        }

        return emails.get(0);
    }

    // Map database columns to response
    private final RowMapper<BeneficiaryResponse> beneficiaryRowMapper =
            (ResultSet rs, int rowNum) -> new BeneficiaryResponse(
                    rs.getLong("id"),
                    rs.getString("reference_no"),
                    rs.getString("beneficiary_name"),
                    rs.getString("beneficiary_account"),
                    rs.getString("beneficiary_bank"),
                    rs.getString("beneficiary_ifsc"),
                    rs.getBigDecimal("single_transaction_limit"),
                    rs.getString("beneficiary_email"),
                    rs.getString("req_status"),
                    rs.getBoolean("is_verified"),
                    rs.getBoolean("is_active"),
                    rs.getObject("created_on", OffsetDateTime.class)
            );

    // Save beneficiary with PENDING status
    public Long saveBeneficiary(
            String branchCode,
            String customerNo,
            String beneficiaryName,
            String beneficiaryAccount,
            String beneficiaryBank,
            String beneficiaryIfsc,
            BigDecimal singleTransactionLimit,
            String beneficiaryEmail,
            Long createdBy) {

        return jdbc.queryForObject("""
            INSERT INTO public."MB004011" (
                branch_code,
                customer_no,
                beneficiary_name,
                beneficiary_account_no,
                confirm_account_no,
                beneficiary_bank_name,
                beneficiary_ifsc,
                beneficiary_email,
                transaction_limit,
                req_status,
                created_by,
                created_on
            )
            VALUES (
                ?, ?, ?, ?, ?, ?, ?, ?, ?,
                'PENDING', ?, NOW()
            )
            RETURNING id
            """,
            Long.class,
            branchCode,
            customerNo,
            beneficiaryName,
            beneficiaryAccount,
            beneficiaryAccount,
            beneficiaryBank,
            beneficiaryIfsc,
            beneficiaryEmail,
            singleTransactionLimit,
            createdBy);
    }

    // Common beneficiary SELECT
    private static final String BENEFICIARY_SELECT = """
        SELECT
            id,
            reference_no,
            beneficiary_name,
            beneficiary_account_no AS beneficiary_account,
            beneficiary_bank_name AS beneficiary_bank,
            beneficiary_ifsc,
            transaction_limit AS single_transaction_limit,
            beneficiary_email,
            req_status,
            (req_status = 'APPROVED') AS is_verified,
            (req_status <> 'CANCELLED') AS is_active,
            created_on
        FROM public."MB004011"
        """;

    // Find beneficiary belonging to customer
    public Optional<BeneficiaryResponse> findByIdAndCustomer(
            Long beneficiaryId,
            String customerNo) {

        List<BeneficiaryResponse> results = jdbc.query(
                BENEFICIARY_SELECT + """
                    WHERE id = ?
                      AND customer_no = ?
                    """,
                beneficiaryRowMapper,
                beneficiaryId,
                customerNo);

        return results.stream().findFirst();
    }

    // Check pending beneficiary
    public boolean isPendingBeneficiary(
            Long beneficiaryId,
            String customerNo) {

        Integer count = jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM public."MB004011"
            WHERE id = ?
              AND customer_no = ?
              AND req_status = 'PENDING'
            """,
            Integer.class,
            beneficiaryId,
            customerNo);

        return count != null && count > 0;
    }

    // Latest PENDING beneficiary of the customer (used when OTP is sent without an id)
    public Optional<Long> findLatestPendingBeneficiaryId(String customerNo) {

        List<Long> ids = jdbc.query("""
            SELECT id
            FROM public."MB004011"
            WHERE customer_no = ?
              AND req_status = 'PENDING'
            ORDER BY created_on DESC, id DESC
            LIMIT 1
            """,
            (rs, rowNum) -> rs.getLong("id"),
            customerNo);

        return ids.stream().findFirst();
    }

    // List customer beneficiaries
    public List<BeneficiaryResponse> findAllByCustomer(
            String customerNo) {

        return jdbc.query(
                BENEFICIARY_SELECT + """
                    WHERE customer_no = ?
                      AND req_status <> 'CANCELLED'
                    ORDER BY created_on DESC
                    """,
                beneficiaryRowMapper,
                customerNo);
    }

    // Save OTP hash
    public void saveOtp(
            Long beneficiaryId,
            String customerNo,
            String otpHash,
            OffsetDateTime expiresAt) {

        jdbc.update("""
            INSERT INTO public."MB004012" (
                beneficiary_id,
                customer_no,
                otp_hash,
                expires_at,
                attempts,
                is_verified
            )
            VALUES (?, ?, ?, ?, 0, FALSE)
            """,
            beneficiaryId,
            customerNo,
            otpHash,
            expiresAt);
    }

    // Get latest OTP
    public Optional<OtpRecord> findLatestOtp(
            Long beneficiaryId,
            String customerNo) {

        List<OtpRecord> results = jdbc.query("""
            SELECT
                id,
                otp_hash,
                expires_at,
                attempts,
                is_verified
            FROM public."MB004012"
            WHERE beneficiary_id = ?
              AND customer_no = ?
            ORDER BY created_on DESC
            LIMIT 1
            """,
            (rs, rowNum) -> new OtpRecord(
                    rs.getLong("id"),
                    rs.getString("otp_hash"),
                    rs.getObject("expires_at", OffsetDateTime.class),
                    rs.getInt("attempts"),
                    MAX_OTP_ATTEMPTS,
                    rs.getBoolean("is_verified")
            ),
            beneficiaryId,
            customerNo);

        return results.stream().findFirst();
    }

    // Increment OTP attempts
    public void incrementOtpAttempts(Long otpId) {

        jdbc.update("""
            UPDATE public."MB004012"
            SET attempts = attempts + 1
            WHERE id = ?
              AND attempts < ?
              AND is_verified = FALSE
            """,
            otpId,
            MAX_OTP_ATTEMPTS);
    }

    // Mark OTP verified
    public void markOtpVerified(Long otpId) {

        jdbc.update("""
            UPDATE public."MB004012"
            SET is_verified = TRUE
            WHERE id = ?
              AND is_verified = FALSE
            """,
            otpId);
    }

    // Approve beneficiary only after successful OTP verification
    public void activateBeneficiary(
            Long beneficiaryId,
            String customerNo) {

        int updated = jdbc.update("""
            UPDATE public."MB004011"
            SET req_status = 'APPROVED'
            WHERE id = ?
              AND customer_no = ?
              AND req_status = 'PENDING'
            """,
            beneficiaryId,
            customerNo);

        if (updated != 1) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Beneficiary approval failed. Check beneficiary status.");
        }
    }

    // Deactivate beneficiary
    public void deactivateBeneficiary(
            Long beneficiaryId,
            String customerNo) {

        jdbc.update("""
            UPDATE public."MB004011"
            SET req_status = 'CANCELLED',
                modified_on = NOW()
            WHERE id = ?
              AND customer_no = ?
              AND req_status <> 'CANCELLED'
            """,
            beneficiaryId,
            customerNo);
    }

    // OTP record
    public record OtpRecord(
            Long id,
            String otpHash,
            OffsetDateTime expiresAt,
            int attempts,
            int maxAttempts,
            boolean verified) {
    }

    // =====================================================================
    // ADD-BENEFICIARY OTP REQUESTS (MB004019)
    // The beneficiary is kept here until the OTP is verified, and only then
    // inserted into MB004011.
    // =====================================================================

    /** One pending add-beneficiary request. */
    public record BeneficiaryOtpRequest(
            Long id,
            String customerNo,
            Long createdBy,
            String branchCode,
            String beneficiaryName,
            String beneficiaryAccount,
            String beneficiaryBank,
            String beneficiaryIfsc,
            String beneficiaryEmail,
            BigDecimal transactionLimit,
            String otpHash,
            String otpSentTo,
            OffsetDateTime expiresAt,
            int attempts,
            int resendCount,
            String status,
            Long beneficiaryId) {
    }

    private final RowMapper<BeneficiaryOtpRequest> otpRequestRowMapper =
            (ResultSet rs, int rowNum) -> new BeneficiaryOtpRequest(
                    rs.getLong("id"),
                    rs.getString("customer_no"),
                    rs.getLong("created_by"),
                    rs.getString("branch_code"),
                    rs.getString("beneficiary_name"),
                    rs.getString("beneficiary_account_no"),
                    rs.getString("beneficiary_bank_name"),
                    rs.getString("beneficiary_ifsc"),
                    rs.getString("beneficiary_email"),
                    rs.getBigDecimal("transaction_limit"),
                    rs.getString("otp_hash"),
                    rs.getString("otp_sent_to"),
                    rs.getObject("expires_at", OffsetDateTime.class),
                    rs.getInt("attempts"),
                    rs.getInt("resend_count"),
                    rs.getString("status"),
                    (Long) rs.getObject("beneficiary_id", Long.class)
            );

    /** Older PENDING requests of the customer can no longer be verified. */
    public void supersedePendingOtpRequests(String customerNo) {

        jdbc.update("""
            UPDATE public."MB004019"
            SET status = 'SUPERSEDED',
                modified_on = NOW()
            WHERE customer_no = ?
              AND status = 'PENDING'
            """,
            customerNo);
    }

    /** Stores the beneficiary details + OTP hash. Returns the request id. */
    public Long createOtpRequest(
            String customerNo,
            Long createdBy,
            String branchCode,
            String beneficiaryName,
            String beneficiaryAccount,
            String beneficiaryBank,
            String beneficiaryIfsc,
            String beneficiaryEmail,
            BigDecimal transactionLimit,
            String otpHash,
            String otpSentTo,
            OffsetDateTime expiresAt) {

        return jdbc.queryForObject("""
            INSERT INTO public."MB004019" (
                customer_no,
                created_by,
                branch_code,
                beneficiary_name,
                beneficiary_account_no,
                beneficiary_bank_name,
                beneficiary_ifsc,
                beneficiary_email,
                transaction_limit,
                otp_hash,
                otp_sent_to,
                expires_at,
                attempts,
                resend_count,
                status,
                created_on
            )
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 0, 'PENDING', NOW())
            RETURNING id
            """,
            Long.class,
            customerNo,
            createdBy,
            branchCode,
            beneficiaryName,
            beneficiaryAccount,
            beneficiaryBank,
            beneficiaryIfsc,
            beneficiaryEmail,
            transactionLimit,
            otpHash,
            otpSentTo,
            expiresAt);
    }

    /** Request of this customer, row-locked for the current transaction. */
    public Optional<BeneficiaryOtpRequest> findOtpRequestForUpdate(
            Long requestId,
            String customerNo) {

        List<BeneficiaryOtpRequest> rows = jdbc.query("""
            SELECT *
            FROM public."MB004019"
            WHERE id = ?
              AND customer_no = ?
            FOR UPDATE
            """,
            otpRequestRowMapper,
            requestId,
            customerNo);

        return rows.stream().findFirst();
    }

    /** New OTP after a resend: new hash, new expiry, attempts reset. */
    public void updateOtpForResend(
            Long requestId,
            String otpHash,
            OffsetDateTime expiresAt) {

        jdbc.update("""
            UPDATE public."MB004019"
            SET otp_hash = ?,
                expires_at = ?,
                attempts = 0,
                resend_count = resend_count + 1,
                modified_on = NOW()
            WHERE id = ?
              AND status = 'PENDING'
            """,
            otpHash,
            expiresAt,
            requestId);
    }

    public void incrementOtpRequestAttempts(Long requestId) {

        jdbc.update("""
            UPDATE public."MB004019"
            SET attempts = attempts + 1,
                modified_on = NOW()
            WHERE id = ?
              AND status = 'PENDING'
            """,
            requestId);
    }

    public void markOtpRequestVerified(Long requestId, Long beneficiaryId) {

        jdbc.update("""
            UPDATE public."MB004019"
            SET status = 'VERIFIED',
                beneficiary_id = ?,
                modified_on = NOW()
            WHERE id = ?
              AND status = 'PENDING'
            """,
            beneficiaryId,
            requestId);
    }

    /** True if the branch exists in the branch master (MB004011 FK). */
    public boolean branchExists(String branchCode) {

        Integer count = jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM public."MB002002"
            WHERE branch_code = ?
            """,
            Integer.class,
            branchCode);

        return count != null && count > 0;
    }

    /** True if this account + IFSC is already an active beneficiary. */
    public boolean existsActiveBeneficiary(
            String customerNo,
            String beneficiaryAccount,
            String beneficiaryIfsc) {

        Integer count = jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM public."MB004011"
            WHERE customer_no = ?
              AND beneficiary_account_no = ?
              AND UPPER(beneficiary_ifsc) = UPPER(?)
              AND req_status = 'APPROVED'
            """,
            Integer.class,
            customerNo,
            beneficiaryAccount,
            beneficiaryIfsc);

        return count != null && count > 0;
    }

    /** Inserts a beneficiary that has already passed OTP verification. */
    public Long saveVerifiedBeneficiary(BeneficiaryOtpRequest request) {

        return jdbc.queryForObject("""
            INSERT INTO public."MB004011" (
                branch_code,
                customer_no,
                beneficiary_name,
                beneficiary_account_no,
                confirm_account_no,
                beneficiary_bank_name,
                beneficiary_ifsc,
                beneficiary_email,
                transaction_limit,
                req_status,
                created_by,
                created_on
            )
            VALUES (
                ?, ?, ?, ?, ?, ?, ?, ?, ?,
                'APPROVED', ?, NOW()
            )
            RETURNING id
            """,
            Long.class,
            request.branchCode(),
            request.customerNo(),
            request.beneficiaryName(),
            request.beneficiaryAccount(),
            request.beneficiaryAccount(),
            request.beneficiaryBank(),
            request.beneficiaryIfsc(),
            request.beneficiaryEmail(),
            request.transactionLimit(),
            request.createdBy());
    }

    // Update beneficiary details
    public int updateBeneficiaryDetails(
            Long beneficiaryId,
            String customerNo,
            String beneficiaryName,
            BigDecimal singleTransactionLimit) {

        return jdbc.update("""
                UPDATE public."MB004011"
                SET beneficiary_name = ?,
                    transaction_limit = ?,
                    modified_on = NOW()
                WHERE id = ?
                  AND customer_no = ?
                  AND req_status = 'APPROVED'
                """,
                beneficiaryName,
                singleTransactionLimit,
                beneficiaryId,
                customerNo);
    }
}