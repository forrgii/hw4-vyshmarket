package ru.hse.vyshmarket.contract;

import java.time.Instant;

public record ApiError(
        String code,
        String message,
        Instant timestamp) {
}
