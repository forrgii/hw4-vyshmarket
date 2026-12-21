package ru.hse.vyshmarket.payments;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hse.vyshmarket.contract.PaymentCompleted;
import ru.hse.vyshmarket.messaging.OutboxWriter;

import java.time.Instant;
import java.util.UUID;

@Service
public class PaymentProcessor {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final OutboxWriter outbox;

    public PaymentProcessor(JdbcTemplate jdbc, PlatformTransactionManager transactionManager, OutboxWriter outbox) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.outbox = outbox;
    }

    public boolean processNext() {
        return Boolean.TRUE.equals(transactions.execute(status -> processLocked()));
    }

    private boolean processLocked() {
        var pending = jdbc.query("""
                SELECT event_id, order_id, user_id, amount_minor FROM payment_inbox
                WHERE processed_at IS NULL ORDER BY received_at, event_id
                LIMIT 1 FOR UPDATE SKIP LOCKED
                """, (row, index) -> new InboxItem(row.getObject("event_id", UUID.class),
                row.getObject("order_id", UUID.class), row.getObject("user_id", UUID.class), row.getLong("amount_minor")));
        if (pending.isEmpty()) {
            return false;
        }
        InboxItem event = pending.getFirst();
        UUID outcomeId = UUID.randomUUID();
        // Уникальный order_id резервируется до списания: другой eventId также не может оплатить заказ повторно.
        int inserted = jdbc.update("""
                INSERT INTO payments(order_id, user_id, amount_minor, outcome_event_id)
                VALUES (?, ?, ?, ?) ON CONFLICT (order_id) DO NOTHING
                """, event.orderId(), event.userId(), event.amountMinor(), outcomeId);
        if (inserted == 0) {
            var original = jdbc.queryForObject("SELECT user_id, amount_minor FROM payments WHERE order_id = ?",
                    (row, index) -> new PaymentIdentity(row.getObject("user_id", UUID.class), row.getLong("amount_minor")),
                    event.orderId());
            boolean conflict = !original.userId().equals(event.userId()) || original.amountMinor() != event.amountMinor();
            markProcessed(event.eventId(), conflict ? "ORDER_CONFLICT: userId или amountMinor отличаются от исходного платежа." : null);
            return true;
        }
        int debited = jdbc.update("""
                UPDATE accounts SET balance_minor = balance_minor - ?
                WHERE user_id = ? AND balance_minor >= ?
                """, event.amountMinor(), event.userId(), event.amountMinor());
        String reason;
        if (debited == 1) {
            reason = "PAID";
        } else {
            Boolean accountExists = jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM accounts WHERE user_id = ?)",
                    Boolean.class, event.userId());
            reason = Boolean.TRUE.equals(accountExists) ? "INSUFFICIENT_FUNDS" : "ACCOUNT_NOT_FOUND";
        }
        Instant completedAt = Instant.now();
        jdbc.update("""
                UPDATE payments SET successful = ?, reason = ?, completed_at = ? WHERE order_id = ?
                """, debited == 1, reason, java.sql.Timestamp.from(completedAt), event.orderId());
        outbox.append(outcomeId, "payment.completed", new PaymentCompleted(outcomeId, event.orderId(), event.userId(),
                event.amountMinor(), debited == 1, reason, completedAt));
        markProcessed(event.eventId(), null);
        return true;
    }

    private void markProcessed(UUID eventId, String error) {
        jdbc.update("UPDATE payment_inbox SET processed_at = now(), error = ? WHERE event_id = ?", error, eventId);
    }

    private record InboxItem(UUID eventId, UUID orderId, UUID userId, long amountMinor) { }
    private record PaymentIdentity(UUID userId, long amountMinor) { }
}
