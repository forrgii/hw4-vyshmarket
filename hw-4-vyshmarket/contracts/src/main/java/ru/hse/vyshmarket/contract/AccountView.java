package ru.hse.vyshmarket.contract;

import java.util.UUID;
import java.time.Instant;
import java.math.BigDecimal;

public record AccountView(
        UUID userId,
        BigDecimal balance,
        String currency,
        Instant createdAt) {
}
