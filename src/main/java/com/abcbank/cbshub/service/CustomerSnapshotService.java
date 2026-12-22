package com.abcbank.cbshub.service;

import com.abcbank.cbshub.common.CbsHubException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** CBS login -> customer -> accounts, normalised into one provider-neutral contract. */
@Service
public class CustomerSnapshotService {
    public record Account(String accountNo, String accountType, String status, String branchCode, String balance) {}
    public record Snapshot(String customerNo, String mobile, String email, String title, String firstName,
            String middleName, String lastName, String dob, String gender, String address, String city,
            String state, String pincode, String branchCode, boolean active, List<Account> accounts) {}

    private final CbsIntegrationService cbs;
    private final ObjectMapper mapper;
    @Value("${CBS_MOCK:false}") private boolean mock;
    @Value("${CBS_MOCK_EMAIL:test@example.com}") private String mockEmail;

    private final CbsDatabaseSource database;
    @Value("${CBS_SOURCE:API}") private String source;

    public CustomerSnapshotService(CbsIntegrationService cbs, ObjectMapper mapper, CbsDatabaseSource database) {
        this.database = database;
        this.cbs = cbs;
        this.mapper = mapper;
    }

    public Snapshot fetch(String tenant, String customerNo, String mobileNo) {
        if (customerNo == null || mobileNo == null) throw notMatched();
        if (mock) return mockSnapshot(customerNo, mobileNo);
        if ("DB".equalsIgnoreCase(source)) return database.fetch(customerNo, mobileNo);

        String token = text(plain(cbs.login(tenant, null, null, null)), "token", "accessToken", "jwtToken", "access_token");
        if (token == null) throw new CbsHubException("CBS_LOGIN_NO_TOKEN", "CBS login returned no token.", HttpStatus.BAD_GATEWAY);

        Object customer = plain(cbs.execute(tenant, "GetCustomerDetail", token, mapper.valueToTree(Map.of(
                "customerNo", customerNo, "mobileNo", mobileNo, "includeAccounts", "Y"))));
        String cbsNo = text(customer, "customerNo", "customerId", "custNo");
        String cbsMobile = last10(text(customer, "mobileNo", "mobile", "mobileNumber"));
        if (!customerNo.equalsIgnoreCase(cbsNo) || !mobileNo.equals(cbsMobile)) throw notMatched();

        List<Account> accounts = new ArrayList<>();
        for (Map<?, ?> a : accountRows(customer)) {
            String no = text(a, "fullAccountNo", "accountNo", "accountNumber");
            if (no == null) continue;
            Object detail = plain(cbs.execute(tenant, "GetAccountDetail", token, mapper.valueToTree(Map.of(
                    "accounts", List.of(Map.of("fullAccountNo", no, "includeDetails", true))))));
            Object[] src = {detail, a};
            accounts.add(new Account(no,
                    first(src, "accountType", "productName"),
                    first(src, "accountStatus", "status"),
                    first(src, "branchCode", "brCode"),
                    first(src, "availableBalance", "balance", "currentBalance", "clearBalance")));
        }

        String status = text(customer, "customerStatus", "status");
        return new Snapshot(cbsNo, cbsMobile,
                text(customer, "email", "emailId"), text(customer, "title", "salutation"),
                text(customer, "longName", "fullName", "firstName", "customerName", "name"), text(customer, "middleName"),
                text(customer, "lastName"), text(customer, "dob", "dateOfBirth", "birthDate"),
                text(customer, "gender", "sex"), text(customer, "address", "address1", "addressLine1"),
                text(customer, "city"), text(customer, "state"), text(customer, "pincode", "pinCode", "zip"),
                text(customer, "branchCode", "brCode", "homeBranch"),
                status == null || status.equalsIgnoreCase("ACTIVE") || status.equalsIgnoreCase("A"), accounts);
    }

    private Snapshot mockSnapshot(String no, String mobile) {
        if (!"TESTCUST001".equals(no) || !"9876543210".equals(mobile)) throw notMatched();
        return new Snapshot(no, mobile, mockEmail, "Mr.", "Amit", "", "Patil", LocalDate.of(1990, 1, 15).toString(),
                "Male", "12 Test Road", "Pune", "Maharashtra", "411001", "PROG001001", true,
                List.of(new Account("99000000001", "SAVINGS", "ACTIVE", "PROG001001", "25000.00")));
    }

    private CbsHubException notMatched() {
        return new CbsHubException("CBS_CUSTOMER_NOT_MATCHED", "Customer details could not be verified.", HttpStatus.NOT_FOUND);
    }

    private Object plain(JsonNode node) { return node == null ? null : mapper.convertValue(node, Object.class); }

    /** Case-insensitive search, shallowest match first, so response envelopes do not matter. */
    private static String text(Object root, String... names) {
        for (String name : names) {
            Deque<Object> queue = new ArrayDeque<>();
            if (root != null) queue.add(root);
            while (!queue.isEmpty()) {
                Object next = queue.poll();
                if (next instanceof Map<?, ?> map) {
                    for (var e : map.entrySet()) {
                        Object v = e.getValue();
                        if (v instanceof Map || v instanceof List) queue.add(v);
                        else if (v != null && name.equalsIgnoreCase(String.valueOf(e.getKey())) && !v.toString().isBlank())
                            return v.toString().trim();
                    }
                } else if (next instanceof List<?> list) {
                    list.stream().filter(Objects::nonNull).forEach(queue::add);
                }
            }
        }
        return null;
    }

    private static String first(Object[] sources, String... names) {
        for (Object s : sources) { String v = text(s, names); if (v != null) return v; }
        return null;
    }

    private static List<Map<?, ?>> accountRows(Object node) {
        List<Map<?, ?>> out = new ArrayList<>();
        if (node instanceof Map<?, ?> map) {
            map.forEach((k, v) -> {
                if (String.valueOf(k).toLowerCase().contains("account") && v instanceof List<?> list)
                    list.forEach(i -> { if (i instanceof Map<?, ?> m) out.add(m); });
                else out.addAll(accountRows(v));
            });
        }
        return out;
    }

    private static String last10(String value) {
        if (value == null) return null;
        String d = value.replaceAll("\\D", "");
        return d.length() > 10 ? d.substring(d.length() - 10) : d;
    }
}
