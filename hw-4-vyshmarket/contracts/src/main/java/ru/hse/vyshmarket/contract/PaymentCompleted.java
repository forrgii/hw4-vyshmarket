package ru.hse.vyshmarket.contract;

import java.util.UUID;
import java.time.Instant;

public record PaymentCompleted(
        UUID eventId,
        UUID orderId,
        UUID userId,
        long amountMinor,
        boolean successful,
        String reason,
        Instant occurredAt) {
}
