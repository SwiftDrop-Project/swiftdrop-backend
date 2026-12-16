package com.swiftdrop.webhooks.internal.dto;

import com.swiftdrop.webhooks.internal.domain.DeliveryStatus;
import com.swiftdrop.webhooks.internal.domain.RetryPolicy;
import com.swiftdrop.webhooks.internal.domain.WebhookDelivery;

import java.time.Instant;
import java.util.UUID;

/**
 * A delivery as the merchant sees it (API.md "Delivery (response)"). The payload is not included (the merchant got
 * it), and neither is anything the merchant's server answered: only its status code and a short error code.
 * {@code merchantRetries} is how many times the merchant retried it, {@code merchantRetriesLeft} how many retries
 * they still have (admin and automatic retries change neither). {@code attempts} counts the sends of the current
 * round (a retry starts a new one at 0); {@code totalAttempts} counts every send and is never reset.
 */
public record WebhookDeliveryResponse(UUID id, UUID subscriptionId, UUID eventId, String eventType,
                                      String trackingNumber, String merchantOrderRef,
                                      DeliveryStatus status, int attempts, int totalAttempts, int merchantRetries,
                                      int merchantRetriesLeft, Integer lastStatusCode, String lastError,
                                      Instant nextAttemptAt, Instant createdAt, Instant deliveredAt) {

    /** {@code trackingNumber} and {@code merchantOrderRef} are null for a test ping. */
    public static WebhookDeliveryResponse from(WebhookDelivery delivery) {
        return new WebhookDeliveryResponse(delivery.getId(), delivery.getSubscriptionId(), delivery.getEventId(),
                delivery.eventType().wireName(), delivery.getTrackingNumber(), delivery.getMerchantOrderRef(),
                delivery.getStatus(), delivery.getAttempts(), delivery.getTotalAttempts(),
                delivery.getMerchantRetryCount(), retriesLeft(delivery), delivery.getLastStatusCode(),
                delivery.getLastError(), delivery.getNextAttemptAt(), delivery.getCreatedAt(),
                delivery.getDeliveredAt());
    }

    /** Never negative, even if the limit is lowered later. */
    static int retriesLeft(WebhookDelivery delivery) {
        return Math.max(0, RetryPolicy.MERCHANT_RETRY_LIMIT - delivery.getMerchantRetryCount());
    }
}
