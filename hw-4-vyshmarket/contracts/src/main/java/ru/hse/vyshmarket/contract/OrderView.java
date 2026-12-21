package ru.hse.vyshmarket.contract;

import java.util.UUID;
import java.time.Instant;
import java.math.BigDecimal;

public record OrderView(
        UUID id,
        UUID userId,
        BigDecimal amount,
        String description,
        OrderStatus status,
        String paymentReason,
        Instant createdAt,
        Instant updatedAt) {
}
