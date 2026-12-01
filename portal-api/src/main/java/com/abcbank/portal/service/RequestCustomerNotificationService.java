package com.abcbank.portal.service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RequestCustomerNotificationService {

    private static final Logger log =
            LoggerFactory.getLogger(RequestCustomerNotificationService.class);

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final JdbcTemplate db;

    public RequestCustomerNotificationService(JdbcTemplate db) {
        this.db = db;
    }

    @Transactional
    public void create(
            String customerNo,
            String branchCode,
            String requestType,
            String requestTable,
            long requestRecordId,
            String requestStatus,
            long staffUserId,
            String remarks) {

        if (customerNo == null || customerNo.isBlank()) {
            throw new IllegalStateException("Customer number is missing.");
        }

        String status = requestStatus == null
                ? ""
                : requestStatus.trim().toUpperCase(Locale.ROOT);

        if (!status.equals("APPROVED")
                && !status.equals("REJECTED")
                && !status.equals("HOLD")) {
            throw new IllegalArgumentException(
                    "Unsupported request status: " + status);
        }

        // Find the customer's mobile banking user ID.
        Long customerUserId = db.query(
                "SELECT user_id FROM public.\"MB001001\" " +
                "WHERE customer_no = ? ORDER BY user_id DESC LIMIT 1",
                rs -> rs.next() ? rs.getLong("user_id") : null,
                customerNo
        );

        if (customerUserId == null) {
            throw new IllegalStateException(
                    "Customer user ID not found for " + customerNo);
        }

        // Generate request reference.
        String prefix;

        if (requestTable == null) {
            prefix = "REQ";
        } else {
            prefix = switch (requestTable) {
                case "MB004001" -> "PAY";
                case "MB004002" -> "CHQ";
                case "MB004003" -> "STP";
                case "MB004004" -> "FD";
                case "MB004005" -> "RD";
                case "MB004006" -> "EMI";
                case "MB004007" -> "FDC";
                case "MB004008" -> "SI";
                case "MB004009" -> "LKR";
                case "MB004010" -> "LN";
                case "MB004013" -> "PPY";
                case "MB004014" -> "NOM";
                case "MB004016" -> "KYC";
                default -> "REQ";
            };
        }

        String requestRef = prefix + "-" +
                String.format(Locale.ROOT, "%06d", requestRecordId);

        // Generate unique notification reference.
        String notificationRef = "NTF-" +
                LocalDate.now(IST).format(DateTimeFormatter.BASIC_ISO_DATE) +
                "-" +
                UUID.randomUUID().toString()
                        .substring(0, 8).toUpperCase(Locale.ROOT);

        String type = requestType == null ? "Service" : requestType;

        String title = type + " request " + status;

        String message = switch (status) {
            case "APPROVED" ->
                    "Your " + type + " request (Reference: " +
                    requestRef + ") has been approved.";

            case "REJECTED" ->
                    "Your " + type + " request (Reference: " +
                    requestRef + ") has been rejected.";

            default ->
                    "Your " + type + " request (Reference: " +
                    requestRef + ") is currently on hold.";
        };

        if (remarks != null && !remarks.isBlank()) {
            message += " Remarks: " + remarks.trim();
        }

        // Insert into MB003003 notification history.
        // user_id is VARCHAR, so convert the customer ID to String.
        db.update(
                "INSERT INTO public.\"MB003003\" " +
                "(title, message, branch_code, audience, status, " +
                "recipients, sent_by, created_by, sent_on, " +
                "notification_ref, user_id, customer_no, " +
                "request_reference_id, request_type, request_status, " +
                "request_table, request_record_id, notification_kind, is_read) " +
                "VALUES (?, ?, ?, 'Individual customer', 'Sent', " +
                "1, ?, ?, NOW(), ?, ?, ?, ?, ?, ?, ?, ?, 'REQUEST', FALSE)",

                title,
                message,
                branchCode,
                staffUserId,
                staffUserId,
                notificationRef,
                String.valueOf(customerUserId),
                customerNo,
                requestRef,
                type,
                status,
                requestTable,
                requestRecordId
        );

        // Insert into MB003001 mobile app inbox.
        db.update(
                "INSERT INTO public.\"MB003001\" " +
                "(branch_code, customer_no, notification, category, " +
                "reference_type, reference_id) " +
                "VALUES (?, ?, ?, ?, ?, ?)",

                branchCode,
                customerNo,
                title + ": " + message +
                        " [Notification ID: " + notificationRef + "]",
                "REQUEST_STATUS",
                type,
                requestRef
        );

        log.info(
                "Request notification created: notificationRef={}, " +
                "customerNo={}, userId={}, requestRef={}, status={}",
                notificationRef,
                customerNo,
                customerUserId,
                requestRef,
                status
        );
    }
}