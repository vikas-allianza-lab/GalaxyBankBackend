package com.abcbank.internetbanking.repository;

import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ChequeBookRepository {
    private final JdbcTemplate db;
    public ChequeBookRepository(JdbcTemplate db) { this.db = db; }

    public Map<String, Object> customer(long userId) {
        return db.queryForMap("""
            SELECT user_id, customer_no, branch FROM public."MB001001"
             WHERE user_id = ? AND upper(status) = 'ACTIVE'
               AND upper(user_type) IN ('CU','CUSTOMER')
            """, userId);
    }

    public Map<String, Object> account(String customerNo, String accountNo) {
        return db.queryForMap("""
            SELECT account_no, customer_no, branch_code, account_status, account_type
              FROM public."MB002003" WHERE customer_no = ? AND account_no = ?
            """, customerNo, accountNo);
    }

    public long create(String branchCode, String customerNo, String accountNo,
            String accountStatus, String accountType, String bookType, int leaves,
            String delivery, String deliveryAddress, long userId) {
        return db.queryForObject("""
            INSERT INTO public."MB004002" (
                branch_code, customer_no, account_no, account_status, account_type,
                book_type, no_of_leaves, delivery, delivery_address, created_by
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
            """, Long.class, branchCode, customerNo, accountNo, accountStatus,
            accountType, bookType, leaves, delivery, deliveryAddress, userId);
    }

    private static final String SELECT_COLUMNS = """
        SELECT id, reference_no AS "referenceNo", reference_no AS "displayId", false AS "canEdit", branch_code AS "branchCode",
               customer_no AS "customerNo", account_no AS "accountNumber",
               account_status AS "accountStatus", account_type AS "accountType",
               req_status AS status, delivery,
               CASE WHEN upper(delivery) = 'BRANCH' THEN 'Collect from branch' ELSE 'Delivery address' END AS "deliveryMethod",
               delivery_address AS "deliveryAddress",
               book_type AS "bookType",
               CASE WHEN upper(book_type) = 'PREMIUM' THEN '50 pages' ELSE '25 pages' END AS "chequeBookType",
               no_of_leaves AS "noOfLeaves",
               created_on AS "createdOn", created_on AS "submittedOn", modified_on AS "modifiedOn", verified_on AS "verifiedOn"
          FROM public."MB004002"
        """;

    public List<Map<String, Object>> list(String customerNo, int size, long offset) {
        return db.queryForList(SELECT_COLUMNS +
            " WHERE customer_no = ? ORDER BY created_on DESC, id DESC LIMIT ? OFFSET ?",
            customerNo, size, offset);
    }

    public Map<String, Object> one(String customerNo, long id) {
        return db.queryForMap(SELECT_COLUMNS + " WHERE customer_no = ? AND id = ?", customerNo, id);
    }

    public long count(String customerNo) {
        Long count = db.queryForObject(
            "SELECT count(*) FROM public.\"MB004002\" WHERE customer_no = ?", Long.class, customerNo);
        return count == null ? 0L : count;
    }
}
