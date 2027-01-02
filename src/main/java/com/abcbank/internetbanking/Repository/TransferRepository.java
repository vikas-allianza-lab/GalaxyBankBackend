package com.abcbank.internetbanking.repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** SQL for IB transfers. Uses the same tables as the Portal; creates nothing. */
@Repository
public class TransferRepository {

    // reference_no is read through to_jsonb so this also works where the column is absent.
    private static final String REQUEST_COLUMNS = """
            SELECT t.id AS "requestId", to_jsonb(t)->>'reference_no' AS "referenceNo",
                   t.account_no AS "debitAccountNo", t.pay_mode AS "paymentMode",
                   t.ben_name AS "beneficiaryName", t.ben_account AS "beneficiaryAccountNo",
                   t.ben_ifsc AS "ifscCode", t.ben_bank AS "bankName", t.ben_mobile AS "mobileNo",
                   t.amount AS "amount", t.remarks AS "remarks", t.req_status AS "status",
                   t.created_on AS "createdOn", t.verified_on AS "verifiedOn"
              FROM public."MB004001" t
            """;

    private final JdbcTemplate db;

    public TransferRepository(JdbcTemplate db) { this.db = db; }

    public List<Map<String, Object>> customer(long userId) {
        return db.queryForList("""
                SELECT customer_no, branch FROM public."MB001001"
                 WHERE user_id = ? AND upper(status) = 'ACTIVE' AND upper(user_type) IN ('CU','CUSTOMER')
                """, userId);
    }

    /** Serialises submissions of one customer until the transaction ends. */
    public void lockCustomer(long userId) {
        db.queryForList("SELECT user_id FROM public.\"MB001001\" WHERE user_id = ? FOR UPDATE", userId);
    }

    public List<Map<String, Object>> accounts(String customerNo) {
        return db.queryForList("""
                SELECT a.account_no AS "accountNo", a.account_type AS "accountType",
                       a.account_status AS "accountStatus", a.branch_code AS "branchCode",
                       b.branch_name AS "branchName", b.ifsc_code AS "ifscCode",
                       bal.available_balance AS "availableBalance", bal.as_of AS "balanceAsOf"
                  FROM public."MB002003" a
                  LEFT JOIN public."MB002002" b ON b.branch_code = a.branch_code
                  LEFT JOIN public."MB010002" bal
                         ON bal.account_no = a.account_no AND bal.customer_no = a.customer_no
                 WHERE a.customer_no = ?
                 ORDER BY a.account_no
                """, customerNo);
    }

    public List<Map<String, Object>> beneficiaries(String customerNo) {
        return db.queryForList("""
                SELECT id AS "beneficiaryId", beneficiary_name AS "beneficiaryName",
                       beneficiary_account_no AS "accountNo", upper(beneficiary_ifsc) AS "ifscCode",
                       beneficiary_bank_name AS "bankName", beneficiary_mobile AS "mobileNo",
                       nickname AS "nickname", transaction_limit AS "transactionLimit"
                  FROM public."MB004011"
                 WHERE customer_no = ? AND req_status = 'APPROVED'
                 ORDER BY beneficiary_name
                """, customerNo);
    }

    public List<Map<String, Object>> ifsc(String ifsc) {
        return db.queryForList("""
                SELECT b.ifsc_code AS "ifscCode", bk.bank_name AS "bankName", b.branch_name AS "branchName"
                  FROM public."MB002002" b
                  JOIN public."MB002001" bk ON bk.bank_code = b.bank_code
                 WHERE upper(b.ifsc_code) = ?
                """, ifsc);
    }

    public List<Map<String, Object>> limit(String mode) {
        return db.queryForList("""
                SELECT minimum_amount, maximum_per_transaction, daily_amount_limit, daily_transaction_count
                  FROM public."MB009003"
                 WHERE upper(transaction_type) = ? AND status = 'ACTIVE'
                 ORDER BY modified_on DESC LIMIT 1
                """, mode);
    }

    public Map<String, Object> usedToday(String customerNo, String mode) {
        return db.queryForMap("""
                SELECT coalesce(sum(amount), 0) AS total, count(*) AS cnt FROM public."MB004001"
                 WHERE customer_no = ? AND pay_mode = ?
                   AND req_status NOT IN ('REJECTED','CANCELLED','FAILED')
                   AND created_on >= date_trunc('day', now() AT TIME ZONE 'Asia/Kolkata') AT TIME ZONE 'Asia/Kolkata'
                """, customerNo, mode);
    }

    /** Amount already requested on this account but not yet authorised. */
    public BigDecimal pendingAmount(String accountNo) {
        return db.queryForObject("""
                SELECT coalesce(sum(amount), 0) FROM public."MB004001"
                 WHERE account_no = ? AND req_status IN ('PENDING','HOLD')
                """, BigDecimal.class, accountNo);
    }

    public boolean recentDuplicate(String accountNo, String mode, String benAccount, BigDecimal amount) {
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT exists(SELECT 1 FROM public."MB004001"
                 WHERE account_no = ? AND pay_mode = ? AND ben_account = ? AND amount = ?
                   AND req_status = 'PENDING' AND created_on > now() - interval '2 minutes')
                """, Boolean.class, accountNo, mode, benAccount, amount));
    }

    public long insert(Object... values) {
        return db.queryForObject("""
                INSERT INTO public."MB004001" (branch_code, customer_no, account_no, account_status, account_type,
                    ifsc_code, pay_mode, ben_name, ben_account, ben_bank, ben_branch, ben_ifsc, ben_mobile,
                    amount, remarks, created_by, customer_confirmed_by, customer_confirmed_on)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,now())
                RETURNING id
                """, Long.class, values);
    }

    public List<Map<String, Object>> requests(String customerNo, String status, int size, long offset) {
        return db.queryForList(REQUEST_COLUMNS
                        + " WHERE t.customer_no = ? AND (? = '' OR t.req_status = ?)"
                        + " ORDER BY t.created_on DESC, t.id DESC LIMIT ? OFFSET ?",
                customerNo, status, status, size, offset);
    }

    public List<Map<String, Object>> request(String customerNo, long id) {
        return db.queryForList(REQUEST_COLUMNS + " WHERE t.customer_no = ? AND t.id = ?", customerNo, id);
    }

    public int cancel(String customerNo, long id, long userId) {
        return db.update("""
                UPDATE public."MB004001" SET req_status = 'CANCELLED', modified_by = ?
                 WHERE id = ? AND customer_no = ? AND req_status = 'PENDING'
                """, userId, id, customerNo);
    }

    public void notify(String branch, String customerNo, String message, long requestId) {
        db.update("""
                INSERT INTO public."MB003001" (branch_code, customer_no, notification, category,
                    reference_type, reference_id)
                VALUES (?, ?, ?, 'FUND_TRANSFER', 'FUND_TRANSFER', ?)
                """, branch, customerNo, message, Long.toString(requestId));
    }
}
