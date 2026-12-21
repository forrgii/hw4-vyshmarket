package ru.hse.vyshmarket.contract;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import static org.junit.jupiter.api.Assertions.*;

class AmountsTest {
    @Test
    void preservesExactKopecksAndTrailingZeros() {
        assertEquals(12345L, Amounts.positiveMinor(new BigDecimal("123.4500")));
        assertEquals(new BigDecimal("123.45"), Amounts.decimal(12345));
        assertEquals(new BigDecimal("0.00"), Amounts.decimal(0));
    }

    @Test
    void rejectsNegativeZeroAndFractionsOfKopeck() {
        for (String value : new String[]{"0", "-1", "0.001", "12.345", "1000000000"}) {
            assertThrows(IllegalArgumentException.class, () -> Amounts.positiveMinor(new BigDecimal(value)), value);
        }
        assertThrows(IllegalArgumentException.class, () -> Amounts.positiveMinor(null));
    }

    @Test
    void rejectsExtremeExponentsWithoutAllocatingUnboundedNumbers() {
        assertThrows(IllegalArgumentException.class, () -> Amounts.positiveMinor(new BigDecimal("1e2147483647")));
        assertThrows(IllegalArgumentException.class, () -> Amounts.positiveMinor(new BigDecimal("1e-2147483647")));
    }

    @Test
    void acceptsUpperBoundaryAndRejectsInvalidBalance() {
        assertEquals(Amounts.MAX_MINOR, Amounts.positiveMinor(new BigDecimal("999999999.99")));
        assertThrows(IllegalArgumentException.class, () -> Amounts.decimal(-1));
        assertThrows(IllegalArgumentException.class, () -> Amounts.decimal(Amounts.MAX_MINOR + 1));
    }
}
