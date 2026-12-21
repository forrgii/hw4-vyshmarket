package ru.hse.vyshmarket.messaging;

public final class MarketTopology {
    public static final String EXCHANGE = "market.events";
    public static final String DEAD_EXCHANGE = "market.dead";
    public static final String REQUEST_KEY = "payment.requested";
    public static final String RESULT_KEY = "payment.completed";
    public static final String REQUEST_QUEUE = "market.payment-requests";
    public static final String RESULT_QUEUE = "market.payment-results";

    private MarketTopology() { }
}
