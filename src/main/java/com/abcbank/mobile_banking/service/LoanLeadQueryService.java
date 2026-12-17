package com.abcbank.mobile_banking.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.abcbank.mobile_banking.dto.request.LoanLeadRequest;

@Service
public class LoanLeadQueryService {

    private final JdbcTemplate jdbc;

    // MB003001 NOTIFICATION
    private final RequestNotificationService notificationService;

    public LoanLeadQueryService(
            JdbcTemplate jdbc,
            RequestNotificationService notificationService) {

        this.jdbc = jdbc;
        this.notificationService = notificationService;
    }

    // LON-07: GET PREVIOUSLY USED PRODUCT CODES
    public Map<String, Object> getProductCodes(String customerNo) {

        List<Map<String, Object>> products = jdbc.queryForList("""
            SELECT DISTINCT product_code
            FROM public."MB004010"
            WHERE customer_no = ?
              AND product_code IS NOT NULL
            ORDER BY product_code
            """, customerNo);

        Map<String, Object> response = new LinkedHashMap<>();

        response.put("customerNo", customerNo);
        response.put("productCodes", products);
        response.put("count", products.size());
        response.put(
                "message",
                "Previously used loan product codes retrieved successfully"
        );

        return response;
    }

    // LON-08: GET ALL LOAN APPLICATIONS
    public Map<String, Object> getLoanApplications(String customerNo) {

        List<Map<String, Object>> applications = jdbc.queryForList("""
            SELECT
                id AS request_id,
                reference_no,
                customer_no,
                branch_code,
                mobile,
                email,
                product_code,
                loan_amount,
                tenure_months,
                purpose,
                security_value,
                total_income,
                total_exp,
                inst_amt,
                roi,
                exp_dt,
                yrs_srv,
                occ,
                eligibility,
                req_status,
                created_on,
                modified_on
            FROM public."MB004010"
            WHERE customer_no = ?
            ORDER BY created_on DESC
            """, customerNo);

        Map<String, Object> response = new LinkedHashMap<>();

        response.put("customerNo", customerNo);
        response.put("applications", applications);
        response.put("count", applications.size());
        response.put(
                "message",
                "Loan applications retrieved successfully"
        );

        return response;
    }

    // LON-09: GET LOAN APPLICATION BY ID
    public Map<String, Object> getLoanApplication(
            String customerNo,
            Long id) {

        try {

            Map<String, Object> application = jdbc.queryForMap("""
                SELECT
                    id AS request_id,
                    reference_no,
                    customer_no,
                    branch_code,
                    mobile,
                    email,
                    product_code,
                    loan_amount,
                    tenure_months,
                    purpose,
                    security_value,
                    total_income,
                    total_exp,
                    inst_amt,
                    roi,
                    exp_dt,
                    yrs_srv,
                    occ,
                    eligibility,
                    req_status,
                    created_on,
                    modified_on
                FROM public."MB004010"
                WHERE id = ?
                  AND customer_no = ?
                """, id, customerNo);

            Map<String, Object> response = new LinkedHashMap<>();

            response.put("application", application);
            response.put(
                    "message",
                    "Loan application retrieved successfully"
            );

            return response;

        } catch (EmptyResultDataAccessException ex) {

            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Loan application not found"
            );
        }
    }

    // LON-08: POST FRESH LOAN APPLICATION
    @Transactional
    public Map<String, Object> submitLoanApplication(
            String customerNo,
            LoanLeadRequest request) {

        // 1. Validate authenticated customer number
        if (customerNo == null || customerNo.isBlank()) {

            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Customer login is required"
            );
        }

        // 2. Validate request
        if (request == null) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Loan application details are required"
            );
        }

        // 3. Fetch logged-in customer's details
        Map<String, Object> customer;

        try {

            customer = jdbc.queryForMap("""
                SELECT
                    user_id,
                    customer_no,
                    branch,
                    mobile,
                    email
                FROM public."MB001001"
                WHERE customer_no = ?
                  AND status = 'ACTIVE'
                """, customerNo);

        } catch (EmptyResultDataAccessException ex) {

            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Active customer record not found"
            );
        }

        // 4. Get customer user ID
        Object userId = customer.get("user_id");

        if (!(userId instanceof Number)) {

            throw new ResponseStatusException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "Invalid customer user ID"
            );
        }

        Long createdBy = ((Number) userId).longValue();

        // 5. Get customer branch
        String customerBranch =
                customer.get("branch") == null
                        ? ""
                        : customer.get("branch").toString().trim();

        // 6. Resolve the customer's branch in the branch master (MB002002).
        //    The customer's branch (MB001001.branch) is the branch master code,
        //    e.g. PROG001001 / PROG001002 - same as /api/v1/customers/me.
        //    Old demo code PUNE001 is still accepted as an alias of BR001.
        if (customerBranch.isEmpty()) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Customer has no branch assigned"
            );
        }

        String lookupCode = "PUNE001".equalsIgnoreCase(customerBranch)
                ? "BR001"
                : customerBranch;

        // 7. Validate branch foreign key (and use the exact stored code)
        List<String> branchCodes = jdbc.queryForList("""
            SELECT branch_code
            FROM public."MB002002"
            WHERE UPPER(branch_code) = UPPER(?)
            """,
            String.class,
            lookupCode
        );

        if (branchCodes.isEmpty()) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Customer branch " + customerBranch
                            + " is not present in the branch master (MB002002)"
            );
        }

        String branchCode = branchCodes.get(0);

        // 8. Validate loan product type
        if (request.productType() == null
                || request.productType().isBlank()) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Loan product type is required"
            );
        }

        String productCode = request.productType()
                .trim()
                .toUpperCase();

        // 9. Validate loan amount
        if (request.amount() == null
                || request.amount().signum() <= 0) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Loan amount must be greater than zero"
            );
        }

        // 10. Validate loan tenure
        if (request.tenureMonths() == null
                || request.tenureMonths() < 1
                || request.tenureMonths() > 360) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Loan tenure must be between 1 and 360 months"
            );
        }

        // 11. Validate loan purpose
        if (request.purpose() == null
                || request.purpose().isBlank()) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Loan purpose is required"
            );
        }

        String purpose = request.purpose().trim();

        // 12. Validate total monthly income
        if (request.totalIncome() == null
                || request.totalIncome().signum() < 0) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Total monthly income cannot be negative"
            );
        }

        // 13. Validate household expenses
        if (request.householdExpense() == null
                || request.householdExpense().signum() < 0) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Household expenses cannot be negative"
            );
        }

        // 14. Validate security value when provided
        if (request.securityValue() != null
                && request.securityValue().signum() <= 0) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Security value must be greater than zero"
            );
        }

        // 15. Insert fresh loan application
        // Customer number, mobile and email are fetched from database.
        Map<String, Object> application = jdbc.queryForMap("""
            INSERT INTO public."MB004010" (
                branch_code,
                customer_no,
                mobile,
                email,
                product_code,
                loan_amount,
                tenure_months,
                purpose,
                security_value,
                total_income,
                total_exp,
                inst_amt,
                roi,
                exp_dt,
                yrs_srv,
                occ,
                created_by
            )
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            RETURNING
                id AS request_id,
                reference_no,
                customer_no,
                branch_code,
                product_code,
                loan_amount,
                tenure_months,
                purpose,
                security_value,
                total_income,
                total_exp,
                inst_amt,
                roi,
                exp_dt,
                yrs_srv,
                occ,
                req_status,
                created_on
            """,

            branchCode,
            customerNo,
            customer.get("mobile"),
            customer.get("email"),
            productCode,
            request.amount(),
            request.tenureMonths(),
            purpose,
            request.securityValue(),
            request.totalIncome(),
            request.householdExpense(),
            request.installmentAmount(),
            request.rateOfInterest(),
            request.expiryDate(),
            request.yearsOfService(),
            request.occupation() == null
                    ? null
                    : request.occupation().trim(),
            createdBy
        );

        // 16. Create customer notification in MB003001
        notificationService.createRequestNotification(
                customerNo,
                branchCode,
                "Fresh loan application request #"
                        + application.get("request_id")
                        + " submitted successfully.",
                "SERVICE_REQUEST",
                "LOAN_APPLICATION",
                application.get("request_id")
        );

        // 17. Prepare response
        Map<String, Object> response = new LinkedHashMap<>();

        response.put("customerNo", customerNo);
        response.put("application", application);
        response.put(
                "message",
                "Fresh loan application submitted successfully"
        );

        return response;
    }

    // LON-10: GET EXISTING LOAN HISTORY
    public Map<String, Object> getLoanHistory(String customerNo) {

        List<Map<String, Object>> loans = jdbc.queryForList("""
            SELECT
                a.account_no AS loan_account_no,
                a.customer_no,
                a.branch_code,
                a.account_type,
                a.account_status,
                a.created_on,

                e.emi_amount AS last_emi_payment_request_amount,
                e.req_status AS last_emi_request_status,
                e.created_on AS last_emi_request_date

            FROM public."MB002003" a

            LEFT JOIN LATERAL (
                SELECT
                    p.emi_amount,
                    p.req_status,
                    p.created_on
                FROM public."MB004006" p
                WHERE p.customer_no = a.customer_no
                  AND p.loan_account_no = a.account_no
                ORDER BY p.created_on DESC
                LIMIT 1
            ) e ON TRUE

            WHERE a.customer_no = ?
              AND UPPER(a.account_type) = 'LOAN'

            ORDER BY a.created_on DESC
            """, customerNo);

        Map<String, Object> response = new LinkedHashMap<>();

        response.put("customerNo", customerNo);
        response.put("loanAccounts", loans);
        response.put("count", loans.size());
        response.put(
                "message",
                "Existing loan accounts retrieved successfully"
        );

        return response;
    }

    // LON-02: GET PARTICULAR LOAN ACCOUNT DETAILS
    public Map<String, Object> getLoanDetails(
            String customerNo,
            String loanId) {

        try {

            Map<String, Object> loan = jdbc.queryForMap("""
                SELECT
                    account_no AS loan_account_no,
                    customer_no,
                    branch_code,
                    account_type,
                    account_status,
                    created_on,
                    modified_on,
                    synced_on
                FROM public."MB002003"
                WHERE account_no = ?
                  AND customer_no = ?
                  AND UPPER(account_type) = 'LOAN'
                """,
                loanId,
                customerNo
            );

            Map<String, Object> response = new LinkedHashMap<>();

            response.put("loan", loan);
            response.put(
                    "message",
                    "Loan details retrieved successfully"
            );

            return response;

        } catch (EmptyResultDataAccessException ex) {

            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Loan account not found for logged-in customer"
            );
        }
    }

    // LON-11: GET EMI PAYMENT REQUEST HISTORY
    public Map<String, Object> getEmiRequests(
            String customerNo,
            String loanAccountNo) {

        Integer accountCount = jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM public."MB002003"
            WHERE account_no = ?
              AND customer_no = ?
              AND UPPER(account_type) = 'LOAN'
            """,
            Integer.class,
            loanAccountNo,
            customerNo
        );

        if (accountCount == null || accountCount == 0) {

            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Loan account not found for logged-in customer"
            );
        }

        List<Map<String, Object>> requests = jdbc.queryForList("""
            SELECT
                id AS request_id,
                reference_no,
                loan_account_no,
                emi_amount,
                req_status,
                created_on
            FROM public."MB004006"
            WHERE customer_no = ?
              AND loan_account_no = ?
            ORDER BY created_on DESC
            """,
            customerNo,
            loanAccountNo
        );

        Map<String, Object> response = new LinkedHashMap<>();

        response.put("loanAccountNo", loanAccountNo);
        response.put("emiPaymentRequests", requests);
        response.put("count", requests.size());
        response.put(
                "message",
                "EMI payment request history retrieved successfully"
        );

        return response;
    }

    // EMI-01: GET LOAN DETAILS FOR PAY EMI SCREEN
    public Map<String, Object> getEmiDetails(String customerNo) {

        List<Map<String, Object>> loans = jdbc.queryForList("""
            SELECT
                a.account_no AS loan_account_no,
                a.customer_no,
                a.branch_code,
                a.account_type,
                a.account_status,
                a.created_on,

                e.emi_amount AS last_emi_request_amount,
                e.req_status AS last_emi_request_status,
                e.created_on AS last_emi_request_date

            FROM public."MB002003" a

            LEFT JOIN LATERAL (
                SELECT
                    p.emi_amount,
                    p.req_status,
                    p.created_on
                FROM public."MB004006" p
                WHERE p.customer_no = a.customer_no
                  AND p.loan_account_no = a.account_no
                ORDER BY p.created_on DESC
                LIMIT 1
            ) e ON TRUE

            WHERE a.customer_no = ?
              AND UPPER(a.account_type) = 'LOAN'
              AND UPPER(a.account_status) = 'ACTIVE'

            ORDER BY a.created_on DESC
            """, customerNo);

        Map<String, Object> response = new LinkedHashMap<>();

        response.put("customerNo", customerNo);
        response.put("loanAccounts", loans);
        response.put("count", loans.size());
        response.put(
                "message",
                "Active loan accounts retrieved successfully"
        );

        return response;
    }

    // EMI-02: GET SAVINGS/CURRENT DEBIT ACCOUNTS
    public Map<String, Object> getEmiDebitAccounts(String customerNo) {

        List<Map<String, Object>> accounts = jdbc.queryForList("""
            SELECT
                account_no,
                customer_no,
                branch_code,
                account_type,
                account_status
            FROM public."MB002003"
            WHERE customer_no = ?
              AND UPPER(account_type) IN ('SAVINGS', 'CURRENT')
              AND UPPER(account_status) = 'ACTIVE'
            ORDER BY account_type, account_no
            """, customerNo);

        Map<String, Object> response = new LinkedHashMap<>();

        response.put("customerNo", customerNo);
        response.put("debitAccounts", accounts);
        response.put("count", accounts.size());
        response.put(
                "message",
                "Active debit accounts retrieved successfully"
        );

        return response;
    }
}