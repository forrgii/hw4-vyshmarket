package ru.hse.vyshmarket.orders;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import ru.hse.vyshmarket.contract.PaymentCompleted;

import java.io.IOException;

@Component
public final class PaymentResultListener {
    private final OrderService orders;
    private final ObjectReader reader;

    public PaymentResultListener(OrderService orders, ObjectMapper mapper) {
        this.orders = orders;
        this.reader = mapper.readerFor(PaymentCompleted.class)
                .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
                .with(DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES)
                .with(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
    }

    @RabbitListener(queues = "market.payment-results", ackMode = "AUTO")
    public void receive(Message message) {
        final PaymentCompleted event;
        try {
            if (message == null || message.getBody().length > 65_536) {
                throw new IllegalArgumentException("Ожидается событие размером до 64 КиБ.");
            }
            event = reader.readValue(message.getBody());
            if (event == null) {
                throw new IllegalArgumentException("Событие оплаты не должно быть null.");
            }
        } catch (IOException | IllegalArgumentException exception) {
            throw new AmqpRejectAndDontRequeueException("Некорректное событие payment.completed.", exception);
        }
        try {
            orders.applyPayment(event);
        } catch (InvalidPaymentEvent exception) {
            throw new AmqpRejectAndDontRequeueException(exception.getMessage(), exception);
        }
    }
}
