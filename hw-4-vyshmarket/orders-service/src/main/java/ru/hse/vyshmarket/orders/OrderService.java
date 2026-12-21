package ru.hse.vyshmarket.orders;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hse.vyshmarket.contract.Amounts;
import ru.hse.vyshmarket.contract.OrderStatus;
import ru.hse.vyshmarket.contract.OrderView;
import ru.hse.vyshmarket.contract.PaymentCompleted;
import ru.hse.vyshmarket.contract.PaymentRequested;
import ru.hse.vyshmarket.messaging.OutboxWriter;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
public class OrderService {
    private final OrderRepository repository;
    private final OutboxWriter outbox;
    private final Clock clock;

    public OrderService(OrderRepository repository, OutboxWriter outbox, Clock clock) {
        this.repository = repository;
        this.outbox = outbox;
        this.clock = clock;
    }

    @Transactional
    public OrderView create(UUID userId, BigDecimal amount, String description) {
        requireUser(userId);
        long minor = Amounts.positiveMinor(amount);
        String normalizedDescription = description(description);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        OrderView order = new OrderView(UUID.randomUUID(), userId, Amounts.decimal(minor), normalizedDescription,
                OrderStatus.NEW, null, now, now);
        repository.insert(order, minor);
        PaymentRequested event = new PaymentRequested(UUID.randomUUID(), order.id(), userId, minor, now);
        outbox.append(event.eventId(), "payment.requested", event);
        return order;
    }

    @Transactional(readOnly = true)
    public List<OrderView> list(UUID userId) {
        requireUser(userId);
        return repository.findByUser(userId);
    }

    @Transactional(readOnly = true)
    public OrderView find(UUID userId, UUID orderId) {
        requireUser(userId);
        return repository.findByUserAndId(userId, orderId).orElseThrow(OrderNotFound::new);
    }

    @Transactional
    public void applyPayment(PaymentCompleted event) {
        validate(event);
        OrderView order = repository.lock(event.orderId())
                .orElseThrow(() -> new InvalidPaymentEvent("Результат оплаты относится к неизвестному заказу."));
        if (!order.userId().equals(event.userId()) || Amounts.positiveMinor(order.amount()) != event.amountMinor()) {
            throw new InvalidPaymentEvent("Пользователь или сумма результата оплаты не совпадает с заказом.");
        }
        OrderStatus target = event.successful() ? OrderStatus.FINISHED : OrderStatus.CANCELLED;
        if (order.status() != OrderStatus.NEW) {
            if (order.status() != target || !Objects.equals(order.paymentReason(), event.reason())) {
                throw new InvalidPaymentEvent("Результат оплаты противоречит уже завершённому заказу.");
            }
            return;
        }
        repository.finish(order.id(), target, event.reason(), clock.instant().truncatedTo(ChronoUnit.MICROS));
    }

    private static void validate(PaymentCompleted event) {
        if (event == null || event.eventId() == null || event.orderId() == null || event.userId() == null
                || event.occurredAt() == null || event.amountMinor() <= 0 || event.amountMinor() > Amounts.MAX_MINOR) {
            throw new InvalidPaymentEvent("Некорректные реквизиты результата оплаты.");
        }
        String reason = event.reason();
        if (reason == null || reason.isBlank() || reason.length() > 240
                || reason.codePoints().anyMatch(Character::isISOControl)) {
            throw new InvalidPaymentEvent("Некорректная причина результата оплаты.");
        }
        if (event.successful() && !reason.equals("PAID")) {
            throw new InvalidPaymentEvent("Успешная оплата должна иметь причину PAID.");
        }
        if (!event.successful() && !reason.equals("ACCOUNT_NOT_FOUND") && !reason.equals("INSUFFICIENT_FUNDS")) {
            throw new InvalidPaymentEvent("Неизвестная причина отказа оплаты.");
        }
    }

    private static String description(String value) {
        if (value == null || value.isBlank() || value.length() > 240
                || value.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Описание должно содержать от 1 до 240 символов без управляющих символов.");
        }
        return value.strip();
    }

    private static void requireUser(UUID userId) {
        if (userId == null) {
            throw new IllegalArgumentException("Требуется идентификатор пользователя.");
        }
    }
}
