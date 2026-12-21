package ru.hse.vyshmarket.contract;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class Amounts {
    public static final long MAX_MINOR = 99_999_999_999L;

    private Amounts() { }

    public static long positiveMinor(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0 || amount.precision() > 18
                || amount.scale() < -12 || amount.scale() > 12) {
            throw new IllegalArgumentException("Сумма должна быть положительным числом до 999999999.99 RUB.");
        }
        try {
            long minor = amount.setScale(2, RoundingMode.UNNECESSARY).movePointRight(2).longValueExact();
            if (minor > MAX_MINOR) {
                throw new IllegalArgumentException("Сумма превышает 999999999.99 RUB.");
            }
            return minor;
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("Укажите сумму в рублях с точностью до копейки.");
        }
    }

    public static BigDecimal decimal(long minor) {
        if (minor < 0 || minor > MAX_MINOR) {
            throw new IllegalArgumentException("Денежное значение вне допустимого диапазона.");
        }
        return BigDecimal.valueOf(minor, 2);
    }
}
