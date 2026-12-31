package com.abcbank.portal.service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;

import jakarta.mail.internet.MimeMessage;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RequestCustomerNotificationService {

    private static final Logger log =
            LoggerFactory.getLogger(RequestCustomerNotificationService.class);

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final JdbcTemplate db;
    private final ObjectProvider<JavaMailSender> mailSenders;

    @Value("${spring.mail.username:}")
    private String mailFrom;

    @Value("${portal.payment-documents.bank-name:Progressive Co-operative Bank Ltd}")
    private String bankName;

    public RequestCustomerNotificationService(
            JdbcTemplate db,
            ObjectProvider<JavaMailSender> mailSenders) {
        this.db = db;
        this.mailSenders = mailSenders;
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

        // Insert into MB003001 mobile app inbox.
        db.update(
                "INSERT INTO public.\"MB003001\" " +
                "(branch_code, customer_no, notification, is_read, category, " +
                "reference_type, reference_id) " +
                "VALUES (?, ?, ?, FALSE, ?, ?, ?)",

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

        // Send the customer status email using the application's configured SMTP sender.
        // Email errors are logged and deliberately do not undo the saved request decision
        // or the in-app notification.
        sendStatusEmail(customerNo, requestType, requestRef, status, remarks);
    }
    private void sendStatusEmail(
            String customerNo,
            String requestType,
            String requestRef,
            String status,
            String remarks) {

        try {
            var customers = db.queryForList(
                    "SELECT coalesce(full_name, concat_ws(' ', first_name, middle_name, last_name)) AS full_name, email " +
                    "FROM public.\"MB001001\" WHERE customer_no = ? ORDER BY user_id DESC LIMIT 1",
                    customerNo);

            if (customers.isEmpty()) {
                log.warn("Customer email skipped: customer record not found for {}", customerNo);
                return;
            }

            String email = String.valueOf(customers.get(0).getOrDefault("email", ""));
            String customerName = String.valueOf(customers.get(0).getOrDefault("full_name", "Customer"));
            if (email == null || email.isBlank() || "null".equalsIgnoreCase(email)) {
                log.warn("Customer email skipped: registered email is missing for {}", customerNo);
                return;
            }

            JavaMailSender sender = mailSenders.getIfAvailable();
            if (sender == null) {
                log.warn("Customer status email skipped: JavaMailSender is not configured.");
                return;
            }

            String type = requestType == null || requestType.isBlank() ? "Service" : requestType;
            String statusText = switch (status) {
                case "APPROVED" -> "Verified / Approved";
                case "REJECTED" -> "Rejected";
                case "HOLD" -> "On Hold";
                default -> status;
            };

            String messageText = switch (status) {
                case "APPROVED" -> "Your " + type + " request has been successfully verified and approved.";
                case "REJECTED" -> "Your " + type + " request has been rejected.";
                case "HOLD" -> "Your " + type + " request has been placed on hold.";
                default -> "The status of your " + type + " request has been updated.";
            };

            StringBuilder body = new StringBuilder()
                    .append("Dear ")
                    .append(customerName == null || customerName.isBlank() || "null".equalsIgnoreCase(customerName)
                            ? "Customer" : customerName)
                    .append(",\n\n")
                    .append(messageText)
                    .append("\n\nRequest details:")
                    .append("\nRequest type: ").append(type)
                    .append("\nReference number: ").append(requestRef)
                    .append("\nCurrent status: ").append(statusText)
                    .append("\nDecision date: ")
                    .append(java.time.LocalDate.now(IST).format(DateTimeFormatter.ofPattern("dd MMM yyyy")));

            if (remarks != null && !remarks.isBlank()) {
                body.append("\nRemarks: ").append(remarks.trim());
            }

            body.append("\n\nFor further assistance, please contact your bank branch.")
                    .append("\n\nRegards,\n").append(bankName);

            MimeMessage mail = sender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mail, false, "UTF-8");
            helper.setTo(email);
            if (mailFrom != null && !mailFrom.isBlank()) {
                helper.setFrom(mailFrom);
            }
            helper.setSubject(type + " Request " + statusText + " - " + requestRef);
            helper.setText(body.toString(), false);
            sender.send(mail);

            log.info("Customer status email sent: customerNo={}, reference={}, status={}",
                    customerNo, requestRef, status);
        } catch (Exception ex) {
            log.warn("Customer status email failed but request decision remains saved: customerNo={}, reference={}, status={}, error={}",
                    customerNo, requestRef, status, ex.getMessage());
        }
    }

}
