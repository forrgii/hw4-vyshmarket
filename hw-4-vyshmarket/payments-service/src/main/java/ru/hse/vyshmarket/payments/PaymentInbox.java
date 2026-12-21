package ru.hse.vyshmarket.payments;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hse.vyshmarket.contract.PaymentRequested;

@Service
public class PaymentInbox {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public PaymentInbox(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Transactional
    public boolean accept(PaymentRequested event) {
        final String payload;
        try {
            payload = mapper.writeValueAsString(event);
        } catch (JsonProcessingException exception) {
            throw new AmqpRejectAndDontRequeueException("Не удалось сериализовать событие оплаты.", exception);
        }
        int inserted = jdbc.update("""
                INSERT INTO payment_inbox(event_id, order_id, user_id, amount_minor, payload)
                VALUES (?, ?, ?, ?, ?) ON CONFLICT (event_id) DO NOTHING
                """, event.eventId(), event.orderId(), event.userId(), event.amountMinor(), payload);
        if (inserted == 0) {
            String previous = jdbc.queryForObject("SELECT payload FROM payment_inbox WHERE event_id = ?", String.class, event.eventId());
            try {
                if (!event.equals(mapper.readValue(previous, PaymentRequested.class))) {
                    throw new AmqpRejectAndDontRequeueException("eventId повторно использован с другим содержимым.");
                }
            } catch (JsonProcessingException exception) {
                throw new IllegalStateException("Повреждён payload сохранённого inbox-события.", exception);
            }
        }
        return inserted == 1;
    }
}
