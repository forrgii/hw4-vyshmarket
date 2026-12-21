package ru.hse.vyshmarket.orders;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import ru.hse.vyshmarket.contract.Amounts;
import ru.hse.vyshmarket.contract.OrderStatus;
import ru.hse.vyshmarket.contract.OrderView;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class OrderRepository {
    private static final String COLUMNS = "id, user_id, amount_minor, description, status, payment_reason, created_at, updated_at";
    private static final RowMapper<OrderView> MAPPER = (row, index) -> new OrderView(
            row.getObject("id", UUID.class), row.getObject("user_id", UUID.class),
            Amounts.decimal(row.getLong("amount_minor")), row.getString("description"),
            OrderStatus.valueOf(row.getString("status")), row.getString("payment_reason"),
            row.getTimestamp("created_at").toInstant(), row.getTimestamp("updated_at").toInstant());

    private final JdbcTemplate jdbc;

    public OrderRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(OrderView order, long amountMinor) {
        jdbc.update("""
                INSERT INTO orders (id, user_id, amount_minor, description, status, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'NEW', ?, ?)
                """, order.id(), order.userId(), amountMinor, order.description(),
                Timestamp.from(order.createdAt()), Timestamp.from(order.updatedAt()));
    }

    public List<OrderView> findByUser(UUID userId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM orders WHERE user_id = ? ORDER BY created_at DESC, id", MAPPER, userId);
    }

    public Optional<OrderView> findByUserAndId(UUID userId, UUID id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM orders WHERE id = ? AND user_id = ?", MAPPER, id, userId)
                .stream().findFirst();
    }

    public Optional<OrderView> lock(UUID id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM orders WHERE id = ? FOR UPDATE", MAPPER, id)
                .stream().findFirst();
    }

    public void finish(UUID id, OrderStatus status, String reason, Instant updatedAt) {
        int updated = jdbc.update("""
                UPDATE orders SET status = ?, payment_reason = ?, updated_at = ? WHERE id = ? AND status = 'NEW'
                """, status.name(), reason, Timestamp.from(updatedAt), id);
        if (updated != 1) {
            throw new IllegalStateException("Заблокированный заказ перестал находиться в состоянии NEW.");
        }
    }
}
