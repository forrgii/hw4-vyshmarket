package ru.hse.vyshmarket.orders;

public final class InvalidPaymentEvent extends RuntimeException {
    public InvalidPaymentEvent(String message) {
        super(message);
    }
}
