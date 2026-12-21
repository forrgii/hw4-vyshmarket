package ru.hse.vyshmarket.messaging;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ConfirmedPublisherTest {
    @Test
    void waitsForConfirmAndKeepsStableEventIdentityInPersistentMessage() {
        RabbitTemplate rabbit = mock(RabbitTemplate.class);
        UUID eventId = UUID.randomUUID();
        var firstCorrelation = new AtomicReference<String>();
        doAnswer(invocation -> {
            Message message = invocation.getArgument(2);
            CorrelationData correlation = invocation.getArgument(3);
            assertEquals(eventId.toString(), message.getMessageProperties().getMessageId());
            assertEquals(MessageDeliveryMode.PERSISTENT, message.getMessageProperties().getDeliveryMode());
            assertEquals("application/json", message.getMessageProperties().getContentType());
            if (firstCorrelation.get() == null) firstCorrelation.set(correlation.getId());
            else assertNotEquals(firstCorrelation.get(), correlation.getId());
            correlation.getFuture().complete(new CorrelationData.Confirm(true, null));
            return null;
        }).when(rabbit).send(eq(MarketTopology.EXCHANGE), eq("payment.requested"), any(Message.class), any(CorrelationData.class));
        var publisher = new ConfirmedPublisher(rabbit, Duration.ofSeconds(1));
        publisher.publish(eventId, "payment.requested", "{}");
        publisher.publish(eventId, "payment.requested", "{}");
        verify(rabbit, times(2)).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));
    }

    @Test
    void nackIsNotSuccessfulDelivery() {
        RabbitTemplate rabbit = mock(RabbitTemplate.class);
        doAnswer(invocation -> {
            CorrelationData correlation = invocation.getArgument(3);
            correlation.getFuture().complete(new CorrelationData.Confirm(false, "broker nack"));
            return null;
        }).when(rabbit).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));
        assertThrows(IllegalStateException.class, () -> new ConfirmedPublisher(rabbit, Duration.ofSeconds(1))
                .publish(UUID.randomUUID(), "payment.requested", "{}"));
    }

    @Test
    void unroutableMandatoryMessageIsNotSuccessfulEvenIfExchangeConfirmed() {
        RabbitTemplate rabbit = mock(RabbitTemplate.class);
        doAnswer(invocation -> {
            CorrelationData correlation = invocation.getArgument(3);
            correlation.setReturned(new ReturnedMessage(invocation.getArgument(2), 312, "NO_ROUTE", MarketTopology.EXCHANGE, "unknown"));
            correlation.getFuture().complete(new CorrelationData.Confirm(true, null));
            return null;
        }).when(rabbit).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));
        assertThrows(IllegalStateException.class, () -> new ConfirmedPublisher(rabbit, Duration.ofSeconds(1))
                .publish(UUID.randomUUID(), "unknown", "{}"));
    }

    @Test
    void timeoutIsNotSuccessfulDelivery() {
        RabbitTemplate rabbit = mock(RabbitTemplate.class);
        assertThrows(IllegalStateException.class, () -> new ConfirmedPublisher(rabbit, Duration.ofMillis(20))
                .publish(UUID.randomUUID(), "payment.requested", "{}"));
    }
}
