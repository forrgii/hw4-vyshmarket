package ru.hse.vyshmarket.messaging;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public final class ConfirmedPublisher {
    private final RabbitTemplate rabbit;
    private final Duration timeout;

    public ConfirmedPublisher(RabbitTemplate rabbit, Duration timeout) {
        this.rabbit = rabbit;
        this.timeout = timeout;
    }

    public void publish(UUID eventId, String routingKey, String payload) {
        var properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setContentEncoding(StandardCharsets.UTF_8.name());
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        properties.setMessageId(eventId.toString());
        var message = new Message(payload.getBytes(StandardCharsets.UTF_8), properties);
        // Подтверждение относится к попытке отправки, messageId — к неизменному событию.
        var correlation = new CorrelationData(UUID.randomUUID().toString());
        try {
            rabbit.send(MarketTopology.EXCHANGE, routingKey, message, correlation);
            var confirmation = correlation.getFuture().get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!confirmation.isAck() || correlation.getReturned() != null) {
                throw new IllegalStateException("Брокер не подтвердил доставку события в очередь.");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Ожидание подтверждения брокера прервано.", e);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException("Нет подтверждения брокера; событие останется в outbox.", e);
        }
    }
}
