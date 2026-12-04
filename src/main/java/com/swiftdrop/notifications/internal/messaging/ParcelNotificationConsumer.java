
package com.swiftdrop.notifications.internal.messaging;

import com.swiftdrop.delivery.ParcelStatusChanged;
import com.swiftdrop.infrastructure.messaging.RabbitMessagingConstants;
import com.swiftdrop.notifications.internal.application.ParcelNotificationService;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
@ConditionalOnProperty(
        prefix = "swiftdrop.notifications.consumer",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = false
)
public class ParcelNotificationConsumer {

    private static final Logger log =
            LoggerFactory.getLogger(ParcelNotificationConsumer.class);

    private final JsonMapper jsonMapper;
    private final ParcelNotificationService notificationService;

    public ParcelNotificationConsumer(
            JsonMapper jsonMapper,
            ParcelNotificationService notificationService) {

        this.jsonMapper = jsonMapper;
        this.notificationService = notificationService;
    }

    @RabbitListener(
           queues = RabbitMessagingConstants.NOTIFICATIONS_QUEUE,
            containerFactory = "parcelNotificationListenerFactory"
    )
    public void consume(Message message) throws Exception {

        try {
            ParcelStatusChanged event = jsonMapper.readValue(
                    message.getBody(),
                    ParcelStatusChanged.class
            );

            notificationService.process(event);

        } catch (Exception ex) {

            log.error(
                    "Parcel notification processing failed: {}",
                    ex.getClass().getSimpleName()
            );

            throw ex;
        }
    }
}
