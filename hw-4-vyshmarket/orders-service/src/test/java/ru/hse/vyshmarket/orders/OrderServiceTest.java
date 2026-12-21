package ru.hse.vyshmarket.orders;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.hse.vyshmarket.contract.OrderStatus;
import ru.hse.vyshmarket.contract.OrderView;
import ru.hse.vyshmarket.contract.PaymentCompleted;
import ru.hse.vyshmarket.contract.PaymentRequested;
import ru.hse.vyshmarket.messaging.OutboxWriter;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OrderServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-20T12:00:00Z");
    private OrderRepository repository;
    private OutboxWriter outbox;
    private OrderService service;

    @BeforeEach
    void setup() {
        repository = mock(OrderRepository.class);
        outbox = mock(OutboxWriter.class);
        service = new OrderService(repository, outbox, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void createsNewOrderAndMatchingPaymentRequest() {
        UUID user = UUID.randomUUID();
        OrderView order = service.create(user, new BigDecimal("125.50"), "  Учебник  ");
        assertEquals(OrderStatus.NEW, order.status());
        assertEquals("Учебник", order.description());
        assertEquals(new BigDecimal("125.50"), order.amount());
        verify(repository).insert(order, 12550);
        ArgumentCaptor<PaymentRequested> event = ArgumentCaptor.forClass(PaymentRequested.class);
        verify(outbox).append(any(UUID.class), eq("payment.requested"), event.capture());
        assertEquals(order.id(), event.getValue().orderId());
        assertEquals(user, event.getValue().userId());
        assertEquals(12550, event.getValue().amountMinor());
        assertEquals(NOW, event.getValue().occurredAt());
    }

    @Test
    void rejectsInvalidAmountAndDescriptionBeforeAnyWrite() {
        UUID user = UUID.randomUUID();
        for (String amount : new String[]{"0", "-1", "1.001", "1000000000"}) {
            assertThrows(IllegalArgumentException.class,
                    () -> service.create(user, new BigDecimal(amount), "Книга"));
        }
        for (String description : new String[]{"", "  ", "x".repeat(241), "Книга\nновая"}) {
            assertThrows(IllegalArgumentException.class,
                    () -> service.create(user, BigDecimal.ONE, description));
        }
        verifyNoInteractions(repository, outbox);
    }

    @Test
    void rejectsPaymentForWrongUserOrAmount() {
        UUID id = UUID.randomUUID();
        UUID user = UUID.randomUUID();
        when(repository.lock(id)).thenReturn(Optional.of(order(id, user, OrderStatus.NEW, null)));
        assertThrows(InvalidPaymentEvent.class,
                () -> service.applyPayment(payment(id, UUID.randomUUID(), 100, true, "PAID")));
        assertThrows(InvalidPaymentEvent.class,
                () -> service.applyPayment(payment(id, user, 101, true, "PAID")));
        verify(repository, never()).finish(any(), any(), any(), any());
    }

    @Test
    void treatsSameTerminalResultAsNoOpAndRejectsOppositeResult() {
        UUID id = UUID.randomUUID();
        UUID user = UUID.randomUUID();
        when(repository.lock(id)).thenReturn(Optional.of(order(id, user, OrderStatus.FINISHED, "PAID")));
        service.applyPayment(payment(id, user, 100, true, "PAID"));
        assertThrows(InvalidPaymentEvent.class,
                () -> service.applyPayment(payment(id, user, 100, false, "INSUFFICIENT_FUNDS")));
        verify(repository, never()).finish(any(), any(), any(), any());
    }

    @Test
    void rejectsMalformedAndUnknownPaymentResults() {
        assertThrows(InvalidPaymentEvent.class, () -> service.applyPayment(null));
        assertThrows(InvalidPaymentEvent.class,
                () -> service.applyPayment(payment(UUID.randomUUID(), UUID.randomUUID(), 100, true, "UNEXPECTED")));
        UUID unknown = UUID.randomUUID();
        when(repository.lock(unknown)).thenReturn(Optional.empty());
        assertThrows(InvalidPaymentEvent.class,
                () -> service.applyPayment(payment(unknown, UUID.randomUUID(), 100, true, "PAID")));
    }

    private static OrderView order(UUID id, UUID user, OrderStatus status, String reason) {
        return new OrderView(id, user, new BigDecimal("1.00"), "Книга", status, reason, NOW, NOW);
    }

    private static PaymentCompleted payment(UUID id, UUID user, long minor, boolean successful, String reason) {
        return new PaymentCompleted(UUID.randomUUID(), id, user, minor, successful, reason, NOW);
    }
}
