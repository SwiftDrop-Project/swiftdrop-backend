package com.swiftdrop.notifications;

import com.swiftdrop.IntegrationTest;
import com.swiftdrop.notifications.internal.application.ParcelEmailWorker;
import com.swiftdrop.notifications.internal.messaging.ParcelNotificationConsumer;
import com.swiftdrop.outbox.internal.application.OutboxRelay;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Regression test verifying that enabling the production outbox relay, notification consumer,
 * parcel email worker, and strict Flyway validation starts cleanly and delivers parcel status
 * events end-to-end over RabbitMQ.
 */
@TestPropertySource(properties = {
        "swiftdrop.outbox.relay.enabled=true",
        "swiftdrop.outbox.relay.interval-ms=200",
        "swiftdrop.notifications.consumer.enabled=true",
        "swiftdrop.notifications.email-worker.enabled=true",
        "spring.flyway.ignore-migration-patterns=",
        "server.forward-headers-strategy=native"
})
class ProductionWorkersIntegrationTest extends IntegrationTest {

    @Autowired
    OutboxRelay outboxRelay;

    @Autowired
    ParcelNotificationConsumer notificationConsumer;

    @Autowired
    ParcelEmailWorker emailWorker;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void outboxRelayAndNotificationConsumerProcessBookedParcelEndToEnd() throws Exception {
        assertThat(outboxRelay).isNotNull();
        assertThat(notificationConsumer).isNotNull();
        assertThat(emailWorker).isNotNull();

        String email = uniqueEmail();
        Cookie customer = registerCustomer(email, uniquePhone());

        Map<String, Object> delivery = new LinkedHashMap<>();
        delivery.put("pickup", Map.of(
                "name", "Ayesha Fernando",
                "phone", uniquePhone(),
                "addressLine", "12 Galle Road",
                "city", "Colombo 03",
                "district", "COLOMBO"));
        delivery.put("recipient", Map.of(
                "name", "Kasun Perera",
                "phone", uniquePhone(),
                "addressLine", "45 Peradeniya Road",
                "city", "Kandy",
                "district", "KANDY"));
        delivery.put("weightKg", 1.5);
        delivery.put("lengthCm", 20);
        delivery.put("widthCm", 15);
        delivery.put("heightCm", 10);
        delivery.put("paymentMethod", "AT_PICKUP");

        MvcResult created = postJson("/api/v1/deliveries", delivery, customer)
                .andExpect(status().isCreated())
                .andReturn();
        String parcelId = json.readTree(created.getResponse().getContentAsString()).get("id").asString();
        String trackingNumber = json.readTree(created.getResponse().getContentAsString()).get("trackingNumber").asString();

        // Wait for OutboxRelay -> RabbitMQ -> ParcelNotificationConsumer & DispatchMessaging
        Instant deadline = Instant.now().plus(Duration.ofSeconds(15));
        Integer notificationCount = 0;
        Integer pickupQueueCount = 0;
        while (Instant.now().isBefore(deadline)) {
            notificationCount = jdbc.queryForObject(
                    "SELECT count(*) FROM notifications.parcel_notification WHERE parcel_id = ?::uuid",
                    Integer.class, parcelId);
            pickupQueueCount = jdbc.queryForObject(
                    "SELECT count(*) FROM dispatch.pickup_queue WHERE parcel_id = ?::uuid",
                    Integer.class, parcelId);
            if (notificationCount != null && notificationCount > 0
                    && pickupQueueCount != null && pickupQueueCount > 0) {
                break;
            }
            Thread.sleep(200);
        }

        assertThat(notificationCount).as("parcel_notification created from RabbitMQ").isGreaterThanOrEqualTo(1);
        assertThat(pickupQueueCount).as("dispatch pickup_queue updated from RabbitMQ").isGreaterThanOrEqualTo(1);

        // Run email worker and confirm status email is delivered
        emailWorker.deliverPendingEmails();
        String emailStatus = jdbc.queryForObject(
                "SELECT email_status FROM notifications.parcel_notification WHERE parcel_id = ?::uuid ORDER BY created_at DESC LIMIT 1",
                String.class, parcelId);
        assertThat(emailStatus).isEqualTo("SENT");
        assertThat(mail.messagesTo(email)).anyMatch(m ->
                m.subject().contains("SwiftDrop Parcel Status Update") && m.text().contains(trackingNumber));
    }
}
