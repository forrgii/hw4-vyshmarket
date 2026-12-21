package ru.hse.vyshmarket.contract;

import java.util.UUID;
import java.time.Instant;

public record PaymentRequested(
        UUID eventId,
        UUID orderId,
        UUID userId,
        long amountMinor,
        Instant occurredAt) {
}
