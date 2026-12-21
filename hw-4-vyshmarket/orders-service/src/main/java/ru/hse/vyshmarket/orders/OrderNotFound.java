package ru.hse.vyshmarket.orders;

final class OrderNotFound extends RuntimeException {
    OrderNotFound() {
        super("Заказ не найден.");
    }
}
