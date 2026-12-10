
package com.abcbank.mobile_banking.service;

import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.abcbank.mobile_banking.dto.request.FcmTokenRequest;
import com.abcbank.mobile_banking.dto.response.FcmResponse;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.MessagingErrorCode;
import com.google.firebase.messaging.Notification;

@Service
public class FcmService {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectProvider<FirebaseMessaging> firebaseProvider;

    public FcmService(
            JdbcTemplate jdbcTemplate,
            ObjectProvider<FirebaseMessaging> firebaseProvider) {

        this.jdbcTemplate = jdbcTemplate;
        this.firebaseProvider = firebaseProvider;
    }

    @Transactional
    public void registerToken(
            String customerNo,
            FcmTokenRequest request) {

        // Only allow devices already verified in MB003002.
        Boolean verified = jdbcTemplate.queryForObject(
            """
            SELECT EXISTS (
                SELECT 1
                FROM public."MB003002"
                WHERE customer_no = ?
                  AND device_id = ?
                  AND is_active = TRUE
                  AND verified_on IS NOT NULL
            )
            """,
            Boolean.class,
            customerNo,
            request.deviceId()
        );

        if (!Boolean.TRUE.equals(verified)) {
            throw new IllegalArgumentException(
                "Device is not registered or verified"
            );
        }

        jdbcTemplate.update(
            """
            INSERT INTO public."MB003005"
                (customer_no, device_id, fcm_token,
                 platform, is_active, created_on,
                 updated_on, last_seen_on)
            VALUES (?, ?, ?, ?, TRUE, CURRENT_TIMESTAMP,
                    CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
            ON CONFLICT (customer_no, device_id)
            DO UPDATE SET
                fcm_token = EXCLUDED.fcm_token,
                platform = EXCLUDED.platform,
                is_active = TRUE,
                updated_on = CURRENT_TIMESTAMP,
                last_seen_on = CURRENT_TIMESTAMP
            """,
            customerNo,
            request.deviceId(),
            request.fcmToken(),
            request.platform()
        );
    }

    @Transactional
    public void deactivateToken(
            String customerNo,
            String deviceId) {

        jdbcTemplate.update(
            """
            UPDATE public."MB003005"
            SET is_active = FALSE,
                updated_on = CURRENT_TIMESTAMP
            WHERE customer_no = ?
              AND device_id = ?
            """,
            customerNo,
            deviceId
        );
    }

    public FcmResponse sendTestNotification(String customerNo) {

        FirebaseMessaging firebase = firebaseProvider.getIfAvailable();

        if (firebase == null) {
            return new FcmResponse(
                false,
                "Firebase is disabled. Complete ADC login and enable Firebase.",
                0,
                0
            );
        }

        List<Map<String, Object>> devices = jdbcTemplate.queryForList(
            """
            SELECT id, fcm_token
            FROM public."MB003005"
            WHERE customer_no = ?
              AND is_active = TRUE
            """,
            customerNo
        );

        if (devices.isEmpty()) {
            return new FcmResponse(
                false,
                "No active FCM devices registered",
                0,
                0
            );
        }

        int sent = 0;
        int failed = 0;

        for (Map<String, Object> device : devices) {

            Long id = ((Number) device.get("id")).longValue();
            String token = (String) device.get("fcm_token");

            Message message = Message.builder()
                .setToken(token)
                .setNotification(
                    Notification.builder()
                        .setTitle("GalaxyBank")
                        .setBody("Your notification service is working.")
                        .build()
                )
                .putData("type", "FCM_TEST")
                .build();

            try {
                firebase.send(message);
                sent++;

            } catch (FirebaseMessagingException ex) {

                failed++;

                // Deactivate only tokens confirmed as unregistered.
                if (ex.getMessagingErrorCode()
                        == MessagingErrorCode.UNREGISTERED) {

                    jdbcTemplate.update(
                        """
                        UPDATE public."MB003005"
                        SET is_active = FALSE,
                            updated_on = CURRENT_TIMESTAMP
                        WHERE id = ?
                        """,
                        id
                    );
                }
            }
        }

        return new FcmResponse(
            failed == 0,
            "FCM test completed",
            sent,
            failed
        );
    }
}
