package com.abcbank.internetbanking.service;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.abcbank.internetbanking.dto.TransferRequest;
import com.abcbank.internetbanking.exception.TransferException;
import com.abcbank.internetbanking.repository.TransferRepository;
import com.abcbank.mobile_banking.service.CbsBalanceRefresher;

@Service
public class TransferService {

    private final TransferRepository repo;
    private final CbsBalanceRefresher balances;

    @Value("${internet-banking.transfer.rtgs-min:200000}")
    private BigDecimal rtgsMin;

    @Value("${internet-banking.transfer.imps-max:500000}")
    private BigDecimal impsMax;

    /** false = allow a request when no balance is stored (local testing only). */
    @Value("${internet-banking.transfer.require-balance:true}")
    private boolean requireBalance;

    public TransferService(TransferRepository repo, CbsBalanceRefresher balances) {
        this.repo = repo;
        this.balances = balances;
    }

    private record Customer(long userId, String customerNo) {}

    private record Checked(Customer customer, Map<String, Object> debit, String mode, String ifsc,
                           String bankName, String branchName) {}

    /** Pulls the latest CBS balance into MB010002. Call outside a transaction. */
    public void refreshBalances(long userId) {
        try {
            balances.refreshCustomer(customer(userId).customerNo());
        } catch (TransferException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            LoggerFactory.getLogger(getClass()).warn("CBS balance refresh failed: {}", ex.getMessage());
        }
    }

    public List<Map<String, Object>> modes() {
        return List.of(mode("NEFT", "NEFT transfers are processed in RBI settlement batches."),
                mode("RTGS", "RTGS is for high value transfers, settled in real time."),
                mode("IMPS", "IMPS is an instant transfer, available 24x7."));
    }

    private Map<String, Object> mode(String code, String help) {
        Map<String, Object> limit = repo.limit(code).stream().findFirst().orElse(Map.of());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("code", code);
        out.put("helpText", help);
        out.put("minimumAmount", minimum(code, limit));
        out.put("maximumAmount", maximum(code, limit));
        out.put("dailyAmountLimit", limit.get("daily_amount_limit"));
        return out;
    }

    private BigDecimal minimum(String mode, Map<String, Object> limit) {
        BigDecimal configured = (BigDecimal) limit.getOrDefault("minimum_amount", BigDecimal.ZERO);
        return mode.equals("RTGS") ? configured.max(rtgsMin) : configured.max(new BigDecimal("0.01"));
    }

    private BigDecimal maximum(String mode, Map<String, Object> limit) {
        BigDecimal configured = (BigDecimal) limit.get("maximum_per_transaction");
        if (!mode.equals("IMPS")) return configured;
        return configured == null ? impsMax : configured.min(impsMax);
    }

    public List<Map<String, Object>> accounts(long userId) {
        return repo.accounts(customer(userId).customerNo());
    }

    public Map<String, Object> balance(long userId, String accountNo) {
        Map<String, Object> account = ownedAccount(customer(userId).customerNo(), accountNo);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("accountNo", accountNo);
        out.put("availableBalance", account.get("availableBalance"));
        out.put("balanceAsOf", account.get("balanceAsOf"));
        return out;
    }

    public List<Map<String, Object>> beneficiaries(long userId) {
        return repo.beneficiaries(customer(userId).customerNo());
    }

    public Map<String, Object> ifsc(String code) {
        String ifsc = code.trim().toUpperCase(Locale.ROOT);
        if (!ifsc.matches("[A-Z]{4}0[A-Z0-9]{6}")) throw bad("Invalid IFSC code.");
        return repo.ifsc(ifsc).stream().findFirst()
                .orElseThrow(() -> new TransferException(HttpStatus.NOT_FOUND,
                        "IFSC not found in bank records. Please verify it before continuing."));
    }

    public Map<String, Object> review(long userId, TransferRequest r) {
        Checked c = validate(userId, r);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("debitAccountNo", c.debit().get("accountNo"));
        out.put("availableBalance", c.debit().get("availableBalance"));
        out.put("paymentMode", c.mode());
        out.put("beneficiaryName", r.beneficiaryName().trim());
        out.put("beneficiaryAccountNo", r.accountNo().trim());
        out.put("ifscCode", c.ifsc());
        out.put("bankName", c.bankName());
        out.put("branchName", c.branchName());
        out.put("mobileNo", r.mobileNo());
        out.put("amount", r.amount());
        out.put("remarks", r.remarks());
        return out;
    }

    @Transactional
    public Map<String, Object> submit(long userId, TransferRequest r) {
        repo.lockCustomer(userId);
        Checked c = validate(userId, r);
        Map<String, Object> debit = c.debit();
        String accountNo = (String) debit.get("accountNo");
        String benAccount = r.accountNo().trim();
        if (repo.recentDuplicate(accountNo, c.mode(), benAccount, r.amount())) {
            throw new TransferException(HttpStatus.CONFLICT,
                    "The same transfer was just submitted. Please check your request list.");
        }
        long id = repo.insert(debit.get("branchCode"), c.customer().customerNo(), accountNo,
                debit.get("accountStatus"), debit.get("accountType"), debit.get("ifscCode"), c.mode(),
                r.beneficiaryName().trim(), benAccount, c.bankName(), c.branchName(), c.ifsc(), r.mobileNo(),
                r.amount(), r.remarks(), userId, userId);
        repo.notify((String) debit.get("branchCode"), c.customer().customerNo(),
                "Fund Transfer: Your " + c.mode() + " transfer request #" + id
                        + " has been submitted. Awaiting bank authorisation.", id);
        return repo.request(c.customer().customerNo(), id).get(0);
    }

    public List<Map<String, Object>> requests(long userId, String status, int page, int size) {
        int safeSize = Math.min(Math.max(size, 1), 100);
        return repo.requests(customer(userId).customerNo(), status.trim().toUpperCase(Locale.ROOT),
                safeSize, (long) Math.max(page, 0) * safeSize);
    }

    public Map<String, Object> request(long userId, long id) {
        return repo.request(customer(userId).customerNo(), id).stream().findFirst()
                .orElseThrow(() -> new TransferException(HttpStatus.NOT_FOUND, "Transfer request not found."));
    }

    @Transactional
    public Map<String, Object> cancel(long userId, long id) {
        String customerNo = customer(userId).customerNo();
        request(userId, id);
        if (repo.cancel(customerNo, id, userId) != 1) {
            throw new TransferException(HttpStatus.CONFLICT, "Only pending requests can be cancelled.");
        }
        return request(userId, id);
    }

    private Checked validate(long userId, TransferRequest r) {
        Customer customer = customer(userId);
        String mode = r.paymentMode().toUpperCase(Locale.ROOT);
        String ifsc = r.ifscCode().toUpperCase(Locale.ROOT);
        String benAccount = r.accountNo().trim();
        BigDecimal amount = r.amount();

        if (!benAccount.equals(r.reConfirmAccountNo().trim())) throw bad("Beneficiary account numbers do not match.");

        Map<String, Object> debit = ownedAccount(customer.customerNo(), r.debitAccountId().trim());
        if (!"ACTIVE".equalsIgnoreCase(String.valueOf(debit.get("accountStatus")))) {
            throw bad("Debit account is not active.");
        }
        if (benAccount.equals(debit.get("accountNo"))) throw bad("Debit and beneficiary account cannot be the same.");

        Map<String, Object> limit = repo.limit(mode).stream().findFirst().orElse(Map.of());
        BigDecimal min = minimum(mode, limit);
        BigDecimal max = maximum(mode, limit);
        if (amount.compareTo(min) < 0) throw bad(mode + " minimum amount is Rs. " + min.toPlainString() + ".");
        if (max != null && amount.compareTo(max) > 0) {
            throw bad(mode + " maximum amount per transaction is Rs. " + max.toPlainString() + ".");
        }
        if (!limit.isEmpty()) {
            Map<String, Object> used = repo.usedToday(customer.customerNo(), mode);
            if (((BigDecimal) used.get("total")).add(amount)
                    .compareTo((BigDecimal) limit.get("daily_amount_limit")) > 0) {
                throw bad("Daily " + mode + " amount limit exceeded.");
            }
            if (limit.get("daily_transaction_count") instanceof Number n
                    && ((Number) used.get("cnt")).longValue() >= n.longValue()) {
                throw bad("Daily " + mode + " transaction count exceeded.");
            }
        }

        if (debit.get("availableBalance") instanceof BigDecimal available) {
            if (amount.compareTo(available.subtract(repo.pendingAmount((String) debit.get("accountNo")))) > 0) {
                throw bad("Insufficient balance (pending requests are included).");
            }
        } else if (requireBalance) {
            throw new TransferException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Balance is not available right now. Please try again later.");
        }

        String bankName = null;
        String branchName = null;
        for (Map<String, Object> b : repo.beneficiaries(customer.customerNo())) {
            if (benAccount.equals(b.get("accountNo")) && ifsc.equals(b.get("ifscCode"))) {
                bankName = (String) b.get("bankName");
                if (b.get("transactionLimit") instanceof BigDecimal cap && amount.compareTo(cap) > 0) {
                    throw bad("Amount exceeds the limit set for this beneficiary.");
                }
            }
        }
        // MB002002 holds only known branches; an unknown (other bank) IFSC is allowed.
        Optional<Map<String, Object>> known = repo.ifsc(ifsc).stream().findFirst();
        if (known.isPresent()) {
            bankName = (String) known.get().get("bankName");
            branchName = (String) known.get().get("branchName");
        }
        return new Checked(customer, debit, mode, ifsc, bankName, branchName);
    }

    private Customer customer(long userId) {
        Map<String, Object> row = repo.customer(userId).stream().findFirst()
                .orElseThrow(() -> new TransferException(HttpStatus.UNAUTHORIZED, "Customer is not active."));
        String customerNo = (String) row.get("customer_no");
        if (customerNo == null || customerNo.isBlank()) {
            throw new TransferException(HttpStatus.FORBIDDEN, "No customer number is linked to this login.");
        }
        return new Customer(userId, customerNo);
    }

    private Map<String, Object> ownedAccount(String customerNo, String accountNo) {
        return repo.accounts(customerNo).stream()
                .filter(a -> accountNo.equals(a.get("accountNo"))).findFirst()
                .orElseThrow(() -> new TransferException(HttpStatus.FORBIDDEN, "This account does not belong to you."));
    }

    private static TransferException bad(String message) {
        return new TransferException(HttpStatus.BAD_REQUEST, message);
    }
}
