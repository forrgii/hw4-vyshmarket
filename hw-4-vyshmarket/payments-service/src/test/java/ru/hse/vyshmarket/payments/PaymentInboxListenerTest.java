package ru.hse.vyshmarket.payments;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.dao.TransientDataAccessResourceException;
import ru.hse.vyshmarket.contract.PaymentRequested;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PaymentInboxListenerTest {
    private final ObjectMapper mapper = JsonMapper.builder().addModule(new JavaTimeModule()).build();
    private final PaymentInbox inbox = mock(PaymentInbox.class);
    private final PaymentInboxListener listener = new PaymentInboxListener(mapper, inbox);

    @Test
    void returnsOnlyAfterTransactionalInboxAcceptHasReturned() throws Exception {
        PaymentRequested event = event();
        listener.receive(message(mapper.writeValueAsBytes(event)));
        verify(inbox).accept(event);
    }

    @Test
    void transientDatabaseFailurePropagatesForBrokerRedelivery() throws Exception {
        PaymentRequested event = event();
        var failure = new TransientDataAccessResourceException("database unavailable");
        when(inbox.accept(event)).thenThrow(failure);
        assertSame(failure, assertThrows(TransientDataAccessResourceException.class,
                () -> listener.receive(message(mapper.writeValueAsBytes(event)))));
    }

    @Test
    void malformedMissingAndOversizeMessagesAreRejectedWithoutRequeue() {
        for (byte[] bytes : new byte[][]{new byte[65_537], "{broken".getBytes(StandardCharsets.UTF_8),
                "null".getBytes(StandardCharsets.UTF_8), "{}".getBytes(StandardCharsets.UTF_8)}) {
            assertThrows(AmqpRejectAndDontRequeueException.class, () -> listener.receive(message(bytes)));
        }
        verifyNoInteractions(inbox);
    }

    @Test
    void rejectsNegativeFractionalOutOfRangeUnknownAndDuplicateFields() throws Exception {
        PaymentRequested event = event();
        String valid = mapper.writeValueAsString(event);
        for (String invalid : new String[]{valid.replace("\"amountMinor\":125", "\"amountMinor\":-1"),
                valid.replace("\"amountMinor\":125", "\"amountMinor\":1.5"),
                valid.replace("\"amountMinor\":125", "\"amountMinor\":100000000000"),
                valid.substring(0, valid.length() - 1) + ",\"unexpected\":true}",
                valid.substring(0, valid.length() - 1) + ",\"amountMinor\":125}"}) {
            assertNotEquals(valid, invalid);
            assertThrows(AmqpRejectAndDontRequeueException.class,
                    () -> listener.receive(message(invalid.getBytes(StandardCharsets.UTF_8))), invalid);
        }
        verifyNoInteractions(inbox);
    }

    private static PaymentRequested event() {
        return new PaymentRequested(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 125, Instant.now());
    }

    private static Message message(byte[] bytes) {
        return new Message(bytes, new MessageProperties());
    }
}
