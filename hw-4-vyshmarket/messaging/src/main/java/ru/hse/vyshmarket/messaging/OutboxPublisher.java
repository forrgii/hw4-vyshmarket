package ru.hse.vyshmarket.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

public final class OutboxPublisher {
    private static final Logger LOG = LoggerFactory.getLogger(OutboxPublisher.class);
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ConfirmedPublisher publisher;

    public OutboxPublisher(JdbcTemplate jdbc, TransactionTemplate transactions, ConfirmedPublisher publisher) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.publisher = publisher;
    }

    @Scheduled(fixedDelayString = "${app.outbox.publish-delay:500}")
    public void publishAvailable() {
        for (int i = 0; i < 20; i++) {
            try {
                if (!publishOne()) return;
            } catch (RuntimeException e) {
                LOG.warn("Outbox сохранён для повтора: {}", e.getMessage());
                return;
            }
        }
    }

    public boolean publishOne() {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            var events = jdbc.query("""
                    SELECT id, routing_key, payload FROM outbox_events
                    WHERE published_at IS NULL ORDER BY created_at, id
                    LIMIT 1 FOR UPDATE SKIP LOCKED
                    """, (row, index) -> new OutgoingEvent(row.getObject("id", UUID.class),
                    row.getString("routing_key"), row.getString("payload")));
            if (events.isEmpty()) return false;
            OutgoingEvent event = events.getFirst();
            publisher.publish(event.id(), event.routingKey(), event.payload());
            // Сбой после confirm и до commit даст повтор; он безопасен для inbox и order_id.
            jdbc.update("UPDATE outbox_events SET published_at = now() WHERE id = ?", event.id());
            return true;
        }));
    }

    private record OutgoingEvent(UUID id, String routingKey, String payload) { }
}
