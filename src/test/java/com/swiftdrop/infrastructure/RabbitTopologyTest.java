package com.swiftdrop.infrastructure;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.DefaultConsumer;
import com.rabbitmq.client.Envelope;
import com.rabbitmq.client.ShutdownSignalException;
import com.swiftdrop.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.MessageListenerContainer;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.AbstractMessageListenerContainer;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.beans.factory.annotation.Autowired;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/** A parcel.status.changed message on the parcel.events exchange reaches both durable queues. */
class RabbitTopologyTest extends IntegrationTest {

    /** The webhooks module's consumer of webhooks.q (WebhookEventListener). */
    private static final String WEBHOOKS_LISTENER_ID = "webhooks-parcel-events";
    private static final String EXCHANGE = "parcel.events";
    private static final String ROUTING_KEY = "parcel.status.changed";
    private static final List<String> TARGET_QUEUES = List.of("notifications.q", "webhooks.q");
    private static final Duration RECEIVE_TIMEOUT = Duration.ofSeconds(10);

    @Autowired
    RabbitAdmin rabbitAdmin;

    @Autowired
    RabbitTemplate rabbitTemplate;

    @Autowired
    RabbitListenerEndpointRegistry listeners;

    @Test
    void parcelStatusChangedReachesNotificationsAndWebhooks() {
        rabbitAdmin.initialize();
        for (String queue : TARGET_QUEUES) {
            assertThat(rabbitAdmin.getQueueProperties(queue)).as(queue).isNotNull();
        }

        String probe = "topology-test-" + UUID.randomUUID();
        withQueueListenersPaused(() -> {
            rabbitTemplate.convertAndSend(EXCHANGE, ROUTING_KEY, probe);

            for (String queue : TARGET_QUEUES) {
                assertThat(awaitAndAckMessage(queue, probe, RECEIVE_TIMEOUT))
                        .as("probe delivered to %s via real binding", queue)
                        .isEqualTo(probe);
            }
        });
    }

    @Test
    void unrelatedQueuedMessageIsPreservedAndDoesNotBlockTopologyProbe() {
        rabbitAdmin.initialize();
        String unrelated = "unrelated-event-" + UUID.randomUUID();
        String probe = "topology-test-" + UUID.randomUUID();

        withQueueListenersPaused(() -> {
            // Simulate an unrelated event sitting ahead of the probe in both shared queues.
            rabbitTemplate.convertAndSend(EXCHANGE, ROUTING_KEY, unrelated);
            rabbitTemplate.convertAndSend(EXCHANGE, ROUTING_KEY, probe);

            for (String queue : TARGET_QUEUES) {
                assertThat(awaitAndAckMessage(queue, probe, RECEIVE_TIMEOUT))
                        .as("probe delivered to %s behind unrelated message", queue)
                        .isEqualTo(probe);
                // The unrelated message must have been requeued intact (not discarded); ack it here to clean up.
                assertThat(awaitAndAckMessage(queue, unrelated, RECEIVE_TIMEOUT))
                        .as("unrelated message preserved on %s", queue)
                        .isEqualTo(unrelated);
            }
        });
    }

    /**
     * Pauses any running listeners bound to notifications.q or webhooks.q for the duration of the action,
     * and always restores every stopped listener even if the action fails.
     */
    private void withQueueListenersPaused(Runnable action) {
        MessageListenerContainer webhooksConsumer = listeners.getListenerContainer(WEBHOOKS_LISTENER_ID);
        assertThat(webhooksConsumer).as("webhooks.q listener").isNotNull();

        Set<MessageListenerContainer> targets = new LinkedHashSet<>();
        targets.add(webhooksConsumer);
        for (MessageListenerContainer container : listeners.getListenerContainers()) {
            if (container instanceof AbstractMessageListenerContainer amlc
                    && Arrays.stream(amlc.getQueueNames()).anyMatch(TARGET_QUEUES::contains)) {
                targets.add(container);
            }
        }

        List<MessageListenerContainer> stopped = new ArrayList<>();
        try {
            for (MessageListenerContainer container : targets) {
                if (container.isRunning()) {
                    container.stop();
                    stopped.add(container);
                }
            }
            action.run();
        } finally {
            RuntimeException restartFailure = null;
            for (MessageListenerContainer container : stopped) {
                try {
                    container.start();
                } catch (RuntimeException ex) {
                    if (restartFailure == null) {
                        restartFailure = ex;
                    } else {
                        restartFailure.addSuppressed(ex);
                    }
                }
            }
            if (restartFailure != null) {
                throw restartFailure;
            }
        }
    }

    /**
     * Reads from {@code queue} with manual acknowledgements until a message matching {@code expectedBody} arrives,
     * acknowledging only that message and requeuing every unrelated message untouched.
     */
    private String awaitAndAckMessage(String queue, String expectedBody, Duration timeout) {
        return rabbitTemplate.execute(channel -> {
            CompletableFuture<String> matched = new CompletableFuture<>();
            CompletableFuture<Void> cancelled = new CompletableFuture<>();
            AtomicLong matchedTag = new AtomicLong(-1L);
            List<Long> unrelatedTags = new ArrayList<>();

            DefaultConsumer consumer = new DefaultConsumer(channel) {
                @Override
                public void handleDelivery(String consumerTag, Envelope envelope,
                                           AMQP.BasicProperties properties, byte[] body) {
                    String text = new String(body, StandardCharsets.UTF_8);
                    if (expectedBody.equals(text) && matchedTag.compareAndSet(-1L, envelope.getDeliveryTag())) {
                        matched.complete(text);
                    } else {
                        unrelatedTags.add(envelope.getDeliveryTag());
                    }
                }

                @Override
                public void handleCancelOk(String consumerTag) {
                    cancelled.complete(null);
                }

                @Override
                public void handleShutdownSignal(String consumerTag, ShutdownSignalException sig) {
                    cancelled.complete(null);
                }
            };

            String consumerTag = channel.basicConsume(queue, false, consumer);
            try {
                return matched.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException timedOut) {
                return null;
            } finally {
                try {
                    channel.basicCancel(consumerTag);
                    cancelled.get(5, TimeUnit.SECONDS);
                } finally {
                    long tag = matchedTag.get();
                    if (tag != -1L) {
                        channel.basicAck(tag, false);
                    }
                    for (int i = unrelatedTags.size() - 1; i >= 0; i--) {
                        channel.basicNack(unrelatedTags.get(i), false, true);
                    }
                }
            }
        });
    }
}
