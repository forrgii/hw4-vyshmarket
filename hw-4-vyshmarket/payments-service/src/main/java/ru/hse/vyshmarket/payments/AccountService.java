package ru.hse.vyshmarket.payments;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hse.vyshmarket.contract.AccountView;
import ru.hse.vyshmarket.contract.Amounts;

import java.math.BigDecimal;
import java.util.UUID;

@Service
public class AccountService {
    private static final RowMapper<AccountView> ACCOUNT = (row, index) -> new AccountView(
            row.getObject("user_id", UUID.class), Amounts.decimal(row.getLong("balance_minor")),
            "RUB", row.getTimestamp("created_at").toInstant());
    private final JdbcTemplate jdbc;

    public AccountService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public AccountView create(UUID userId) {
        int inserted = jdbc.update("INSERT INTO accounts(user_id) VALUES (?) ON CONFLICT (user_id) DO NOTHING", userId);
        if (inserted == 0) {
            throw new AccountException(HttpStatus.CONFLICT, "ACCOUNT_EXISTS", "Счёт пользователя уже существует.");
        }
        return balance(userId);
    }

    @Transactional
    public AccountView topUp(UUID userId, BigDecimal amount) {
        final long minor;
        try {
            minor = Amounts.positiveMinor(amount);
        } catch (IllegalArgumentException exception) {
            throw new AccountException(HttpStatus.BAD_REQUEST, "INVALID_AMOUNT", exception.getMessage());
        }
        var updated = jdbc.query("""
                UPDATE accounts SET balance_minor = balance_minor + ?
                WHERE user_id = ? AND balance_minor + ? <= ?
                RETURNING user_id, balance_minor, created_at
                """, ACCOUNT, minor, userId, minor, Amounts.MAX_MINOR);
        if (updated.isEmpty()) {
            balance(userId);
            throw new AccountException(HttpStatus.CONFLICT, "BALANCE_OVERFLOW", "Пополнение превышает допустимый баланс.");
        }
        return updated.getFirst();
    }

    public AccountView balance(UUID userId) {
        var accounts = jdbc.query("SELECT user_id, balance_minor, created_at FROM accounts WHERE user_id = ?", ACCOUNT, userId);
        if (accounts.isEmpty()) {
            throw new AccountException(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND", "Счёт пользователя не найден.");
        }
        return accounts.getFirst();
    }
}
