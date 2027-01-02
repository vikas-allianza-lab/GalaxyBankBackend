package com.abcbank.internetbanking.service;

import com.abcbank.internetbanking.dto.request.ChequeBookRequest;
import com.abcbank.internetbanking.repository.ChequeBookRepository;
import com.abcbank.internetbanking.exception.TransferException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Locale;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ChequeBookService {
    private final ChequeBookRepository repo;
    public ChequeBookService(ChequeBookRepository repo) { this.repo = repo; }

    @Transactional
    public Map<String, Object> create(long userId, ChequeBookRequest request) {
        Map<String, Object> customer = activeCustomer(userId);
        String customerNo = String.valueOf(customer.get("customer_no"));
        final Map<String, Object> account;
        try { account = repo.account(customerNo, request.accountNumber().trim()); }
        catch (EmptyResultDataAccessException ex) {
            throw new TransferException(HttpStatus.FORBIDDEN, "This account was not found or does not belong to you.");
        }
        String accountStatus = String.valueOf(account.get("account_status"));
        if (!"ACTIVE".equalsIgnoreCase(accountStatus))
            throw new TransferException(HttpStatus.BAD_REQUEST, "Only active accounts can request a cheque book.");

        String type = request.chequeBookType().trim().toUpperCase(Locale.ROOT);
        boolean premium = type.equals("PREMIUM") || type.startsWith("50");
        String bookType = premium ? "PREMIUM" : "STANDARD";
        int leaves = premium ? 50 : 25;

        String method = request.deliveryMethod().trim().toUpperCase(Locale.ROOT);
        boolean addressDelivery = method.equals("DELIVERY ADDRESS") || method.equals("PRIMARY_ADDRESS") || method.equals("DEFAULT_ADDRESS");
        String delivery = addressDelivery ? "PRIMARY_ADDRESS" : "BRANCH";
        String address = addressDelivery && request.deliveryAddress() != null ? request.deliveryAddress().trim() : null;
        if (addressDelivery && (address == null || address.isBlank()))
            throw new TransferException(HttpStatus.BAD_REQUEST, "Delivery address is required when delivery address is selected.");

        long id = repo.create(String.valueOf(account.get("branch_code")), customerNo,
            String.valueOf(account.get("account_no")), accountStatus,
            String.valueOf(account.get("account_type")), bookType, leaves, delivery, address, userId);
        Map<String, Object> result = repo.one(customerNo, id);
        result.put("message", "Cheque book request submitted successfully.");
        return result;
    }

    public Map<String, Object> list(long userId, int page, int size) {
        String customerNo = customerNo(userId);
        int safeSize = Math.min(Math.max(size, 1), 100);
        int safePage = Math.max(page, 0);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", repo.list(customerNo, safeSize, (long) safePage * safeSize));
        result.put("total", repo.count(customerNo));
        result.put("page", safePage);
        result.put("size", safeSize);
        return result;
    }

    public Map<String, Object> one(long userId, long id) {
        try { return repo.one(customerNo(userId), id); }
        catch (EmptyResultDataAccessException ex) {
            throw new TransferException(HttpStatus.NOT_FOUND, "Cheque-book request not found.");
        }
    }

    private Map<String, Object> activeCustomer(long userId) {
        try {
            Map<String, Object> row = repo.customer(userId);
            if (row.get("customer_no") == null || String.valueOf(row.get("customer_no")).isBlank())
                throw new TransferException(HttpStatus.FORBIDDEN, "No customer number is linked to this login.");
            return row;
        } catch (EmptyResultDataAccessException ex) {
            throw new TransferException(HttpStatus.UNAUTHORIZED, "Customer is not active.");
        }
    }
    private String customerNo(long userId) { return String.valueOf(activeCustomer(userId).get("customer_no")); }
}
