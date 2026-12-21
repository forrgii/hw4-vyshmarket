package ru.hse.vyshmarket.payments;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import ru.hse.vyshmarket.contract.Amounts;
import ru.hse.vyshmarket.contract.PaymentRequested;

@Component
final class PaymentInboxListener {
    private final ObjectMapper mapper;
    private final PaymentInbox inbox;

    PaymentInboxListener(ObjectMapper mapper, PaymentInbox inbox) {
        this.mapper = mapper;
        this.inbox = inbox;
    }

    @RabbitListener(queues = "market.payment-requests", ackMode = "AUTO")
    public void receive(Message message) {
        final PaymentRequested event;
        try {
            if (message.getBody().length > 65_536) {
                throw new IllegalArgumentException("Событие превышает 64 КиБ.");
            }
            event = mapper.readerFor(PaymentRequested.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT).readValue(message.getBody());
            if (event == null || event.eventId() == null || event.orderId() == null || event.userId() == null
                    || event.occurredAt() == null || event.amountMinor() <= 0 || event.amountMinor() > Amounts.MAX_MINOR) {
                throw new IllegalArgumentException("Событие оплаты содержит некорректные поля.");
            }
        } catch (Exception exception) {
            throw new AmqpRejectAndDontRequeueException("Некорректное событие payment.requested.", exception);
        }
        // Возврат из proxy accept означает, что inbox уже зафиксирован; только затем контейнер отправит ack.
        inbox.accept(event);
    }
}
