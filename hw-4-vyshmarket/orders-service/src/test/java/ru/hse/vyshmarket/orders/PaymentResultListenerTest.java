package ru.hse.vyshmarket.orders;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import ru.hse.vyshmarket.contract.PaymentCompleted;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class PaymentResultListenerTest {
    private static final ObjectMapper MAPPER = JsonMapper.builder().addModule(new JavaTimeModule()).build();

    @Test
    void rejectsPoisonEventWithoutRequeue() throws Exception {
        OrderService orders = mock(OrderService.class);
        PaymentCompleted event = event();
        doThrow(new InvalidPaymentEvent("wrong amount")).when(orders).applyPayment(event);
        assertThrows(AmqpRejectAndDontRequeueException.class,
                () -> new PaymentResultListener(orders, MAPPER).receive(message(event)));
    }

    @Test
    void propagatesTransientDatabaseFailureSoBrokerCanRedeliver() throws Exception {
        OrderService orders = mock(OrderService.class);
        PaymentCompleted event = event();
        CannotGetJdbcConnectionException failure = new CannotGetJdbcConnectionException("database unavailable");
        doThrow(failure).when(orders).applyPayment(event);
        assertSame(failure, assertThrows(CannotGetJdbcConnectionException.class,
                () -> new PaymentResultListener(orders, MAPPER).receive(message(event))));
    }

    @Test
    void readsValidRawJsonWithoutTypeIdHeaders() throws Exception {
        OrderService orders = mock(OrderService.class);
        PaymentCompleted event = event();
        new PaymentResultListener(orders, MAPPER).receive(message(event));
        verify(orders).applyPayment(event);
    }

    @Test
    void rejectsMalformedAmbiguousAndIncompleteJsonBeforeCallingDatabase() throws Exception {
        OrderService orders = mock(OrderService.class);
        PaymentResultListener listener = new PaymentResultListener(orders, MAPPER);
        String valid = MAPPER.writeValueAsString(event());
        List<String> invalid = List.of("{", "null", "{}", valid + " {}",
                valid.replace("\"amountMinor\":100", "\"amountMinor\":100.5"),
                valid.replace("\"amountMinor\":100", "\"amountMinor\":100,\"amountMinor\":100"),
                valid.substring(0, valid.length() - 1) + ",\"unexpected\":true}",
                valid.replace("\"successful\":true,", ""),
                valid.replace("\"successful\":true", "\"successful\":null"));
        for (String json : invalid) {
            assertThrows(AmqpRejectAndDontRequeueException.class,
                    () -> listener.receive(new Message(json.getBytes(StandardCharsets.UTF_8))), json);
        }
        assertThrows(AmqpRejectAndDontRequeueException.class,
                () -> listener.receive(new Message(new byte[65_537])));
        verifyNoInteractions(orders);
    }

    private static Message message(PaymentCompleted event) throws Exception {
        return new Message(MAPPER.writeValueAsBytes(event));
    }

    private static PaymentCompleted event() {
        return new PaymentCompleted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                100, true, "PAID", Instant.now());
    }
}
