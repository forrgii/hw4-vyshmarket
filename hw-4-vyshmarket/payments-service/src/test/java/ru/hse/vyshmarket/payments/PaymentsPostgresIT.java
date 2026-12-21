package ru.hse.vyshmarket.payments;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import ru.hse.vyshmarket.contract.AccountView;
import ru.hse.vyshmarket.contract.Amounts;
import ru.hse.vyshmarket.contract.PaymentCompleted;
import ru.hse.vyshmarket.contract.PaymentRequested;
import ru.hse.vyshmarket.messaging.OutboxWriter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.inbox.enabled=false", "app.outbox.enabled=false",
        "spring.rabbitmq.listener.simple.auto-startup=false", "spring.rabbitmq.listener.direct.auto-startup=false",
        "spring.rabbitmq.dynamic=false", "management.health.rabbit.enabled=false"
})
class PaymentsPostgresIT {
    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("payments").withUsername("payments").withPassword("payments");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired AccountService accounts;
    @Autowired PaymentInbox inbox;
    @Autowired PaymentProcessor processor;
    @Autowired OutboxWriter outbox;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ObjectMapper mapper;
    @Autowired TestRestTemplate http;

    @BeforeEach
    void clearDatabase() {
        jdbc.execute("TRUNCATE payment_inbox, payments, accounts, outbox_events");
    }

    @Test
    void parallelTopupsNeverLoseUpdates() throws Exception {
        UUID user = UUID.randomUUID();
        accounts.create(user);
        parallel(80, index -> accounts.topUp(user, new BigDecimal("0.25")));
        assertEquals(new BigDecimal("20.00"), accounts.balance(user).balance());
    }

    @Test
    void concurrentDebitsNeverMakeTheBalanceNegativeOrSpendMoreThanAvailable() throws Exception {
        UUID user = funded("50.00");
        for (int index = 0; index < 100; index++) {
            inbox.accept(event(UUID.randomUUID(), user, 100));
        }
        parallel(8, index -> { while (processor.processNext()) { } });
        assertEquals(new BigDecimal("0.00"), accounts.balance(user).balance());
        assertEquals(50, count("SELECT count(*) FROM payments WHERE successful = true"));
        assertEquals(50, count("SELECT count(*) FROM payments WHERE reason = 'INSUFFICIENT_FUNDS'"));
        assertEquals(100, count("SELECT count(*) FROM outbox_events"));
        assertEquals(100, count("SELECT count(*) FROM payment_inbox WHERE processed_at IS NOT NULL"));
    }

    @Test
    void topupsAndDebitsCanUpdateTheSameAccountConcurrently() throws Exception {
        UUID user = funded("10.00");
        for (int index = 0; index < 50; index++) {
            inbox.accept(event(UUID.randomUUID(), user, 10));
        }
        parallel(100, index -> {
            if (index % 2 == 0) {
                accounts.topUp(user, new BigDecimal("0.10"));
            } else {
                processor.processNext();
            }
        });
        while (processor.processNext()) { }
        assertEquals(new BigDecimal("10.00"), accounts.balance(user).balance());
        assertEquals(50, count("SELECT count(*) FROM payments WHERE successful = true"));
    }

    @Test
    void sameEventAndDistinctEventForTheSameOrderDebitOnlyOnce() throws Exception {
        UUID user = funded("10.00");
        PaymentRequested first = event(UUID.randomUUID(), user, 250);
        assertTrue(inbox.accept(first));
        assertFalse(inbox.accept(first));
        assertTrue(processor.processNext());
        inbox.accept(event(first.orderId(), user, 250));
        assertTrue(processor.processNext());
        assertFalse(processor.processNext());
        assertEquals(new BigDecimal("7.50"), accounts.balance(user).balance());
        assertEquals(1, count("SELECT count(*) FROM payments"));
        assertEquals(1, count("SELECT count(*) FROM outbox_events"));
        assertEquals(2, count("SELECT count(*) FROM payment_inbox WHERE processed_at IS NOT NULL"));
        PaymentCompleted completed = mapper.readValue(jdbc.queryForObject("SELECT payload FROM outbox_events", String.class),
                PaymentCompleted.class);
        assertTrue(completed.successful());
        assertEquals("PAID", completed.reason());
        assertEquals(first.orderId(), completed.orderId());
        assertEquals(250, completed.amountMinor());
    }

    @Test
    void failedPaymentRemainsFailedAfterTopupAndAnotherEventForTheSameOrder() {
        UUID user = UUID.randomUUID();
        accounts.create(user);
        PaymentRequested first = event(UUID.randomUUID(), user, 500);
        inbox.accept(first);
        processor.processNext();
        assertEquals("INSUFFICIENT_FUNDS", jdbc.queryForObject("SELECT reason FROM payments", String.class));
        accounts.topUp(user, new BigDecimal("100.00"));
        inbox.accept(event(first.orderId(), user, 500));
        processor.processNext();
        assertEquals(new BigDecimal("100.00"), accounts.balance(user).balance());
        assertEquals("INSUFFICIENT_FUNDS", jdbc.queryForObject("SELECT reason FROM payments", String.class));
        assertEquals(1, count("SELECT count(*) FROM outbox_events"));
    }

    @Test
    void missingAccountIsATerminalBusinessFailure() {
        PaymentRequested event = event(UUID.randomUUID(), UUID.randomUUID(), 100);
        inbox.accept(event);
        assertTrue(processor.processNext());
        assertEquals("ACCOUNT_NOT_FOUND", jdbc.queryForObject("SELECT reason FROM payments", String.class));
        assertEquals(1, count("SELECT count(*) FROM outbox_events"));
        assertEquals(1, count("SELECT count(*) FROM payment_inbox WHERE processed_at IS NOT NULL"));
    }

    @Test
    void conflictingOrderReplayIsQuarantinedAndOriginalOutcomeIsPreserved() {
        UUID firstUser = funded("10.00");
        UUID otherUser = funded("20.00");
        PaymentRequested original = event(UUID.randomUUID(), firstUser, 250);
        inbox.accept(original);
        processor.processNext();
        UUID outcome = jdbc.queryForObject("SELECT outcome_event_id FROM payments", UUID.class);
        inbox.accept(event(original.orderId(), otherUser, 300));
        processor.processNext();
        assertEquals(new BigDecimal("7.50"), accounts.balance(firstUser).balance());
        assertEquals(new BigDecimal("20.00"), accounts.balance(otherUser).balance());
        assertEquals(outcome, jdbc.queryForObject("SELECT outcome_event_id FROM payments", UUID.class));
        assertEquals(1, count("SELECT count(*) FROM outbox_events"));
        assertEquals(1, count("SELECT count(*) FROM payment_inbox WHERE error LIKE 'ORDER_CONFLICT:%'"));
    }

    @Test
    void conflictingPayloadForTheSameEventIdDoesNotOverwriteInbox() {
        UUID user = funded("10.00");
        PaymentRequested first = event(UUID.randomUUID(), user, 100);
        inbox.accept(first);
        PaymentRequested conflict = new PaymentRequested(first.eventId(), first.orderId(), user, 200, first.occurredAt());
        assertThrows(AmqpRejectAndDontRequeueException.class, () -> inbox.accept(conflict));
        processor.processNext();
        assertEquals(new BigDecimal("9.00"), accounts.balance(user).balance());
        assertEquals(1, count("SELECT count(*) FROM payment_inbox"));
    }

    @Test
    void outboxFailureRollsBackDebitPlaceholderAndInboxAndFreshWorkerCanRetry() {
        UUID user = funded("10.00");
        PaymentRequested event = event(UUID.randomUUID(), user, 250);
        inbox.accept(event);
        jdbc.execute("ALTER TABLE outbox_events ADD CONSTRAINT test_reject_outcome CHECK(routing_key <> 'payment.completed')");
        try {
            assertThrows(DataIntegrityViolationException.class, processor::processNext);
        } finally {
            jdbc.execute("ALTER TABLE outbox_events DROP CONSTRAINT test_reject_outcome");
        }
        assertEquals(new BigDecimal("10.00"), accounts.balance(user).balance());
        assertEquals(0, count("SELECT count(*) FROM payments"));
        assertEquals(0, count("SELECT count(*) FROM outbox_events"));
        assertEquals(1, count("SELECT count(*) FROM payment_inbox WHERE processed_at IS NULL"));
        var restartedWorker = new PaymentProcessor(jdbc, transactions, outbox);
        assertTrue(restartedWorker.processNext());
        assertEquals(new BigDecimal("7.50"), accounts.balance(user).balance());
        assertEquals(1, count("SELECT count(*) FROM payments WHERE successful = true"));
        assertEquals(1, count("SELECT count(*) FROM outbox_events"));
        assertEquals(1, count("SELECT count(*) FROM payment_inbox WHERE processed_at IS NOT NULL"));
    }

    @Test
    void balanceLimitRejectsOverflowWithoutChangingTheAccount() {
        UUID user = funded(Amounts.decimal(Amounts.MAX_MINOR).toPlainString());
        var exception = assertThrows(AccountException.class, () -> accounts.topUp(user, new BigDecimal("0.01")));
        assertEquals(HttpStatus.CONFLICT, exception.status());
        assertEquals("BALANCE_OVERFLOW", exception.code());
        assertEquals(Amounts.decimal(Amounts.MAX_MINOR), accounts.balance(user).balance());
    }

    @Test
    void realHttpSupportsCreateTopupBalanceAndReportsInvalidAmountsAndMissingAccounts() {
        UUID user = UUID.randomUUID();
        var noHeader = http.postForEntity("/accounts", null, String.class);
        assertEquals(HttpStatus.BAD_REQUEST, noHeader.getStatusCode());
        assertEquals(HttpStatus.CREATED, http.postForEntity("/accounts", request(user, null), AccountView.class).getStatusCode());
        assertEquals(HttpStatus.CONFLICT, http.postForEntity("/accounts", request(user, null), String.class).getStatusCode());
        var toppedUp = http.postForEntity("/accounts/topups", request(user, Map.of("amount", new BigDecimal("12.34"))), AccountView.class);
        assertEquals(HttpStatus.OK, toppedUp.getStatusCode());
        assertEquals(new BigDecimal("12.34"), toppedUp.getBody().balance());
        assertEquals("RUB", toppedUp.getBody().currency());
        var balance = http.exchange("/accounts/balance", HttpMethod.GET, request(user, null), AccountView.class);
        assertEquals(new BigDecimal("12.34"), balance.getBody().balance());
        for (String amount : List.of("0", "-1", "0.001", "1000000000")) {
            assertEquals(HttpStatus.BAD_REQUEST, http.postForEntity("/accounts/topups",
                    request(user, Map.of("amount", new BigDecimal(amount))), String.class).getStatusCode(), amount);
        }
        assertEquals(HttpStatus.NOT_FOUND, http.exchange("/accounts/balance", HttpMethod.GET,
                request(UUID.randomUUID(), null), String.class).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND, http.postForEntity("/accounts/topups",
                request(UUID.randomUUID(), Map.of("amount", 1)), String.class).getStatusCode());
    }

    private UUID funded(String amount) {
        UUID user = UUID.randomUUID();
        accounts.create(user);
        accounts.topUp(user, new BigDecimal(amount));
        return user;
    }

    private int count(String sql) {
        return jdbc.queryForObject(sql, Integer.class);
    }

    private static PaymentRequested event(UUID order, UUID user, long amount) {
        return new PaymentRequested(UUID.randomUUID(), order, user, amount, Instant.now());
    }

    private static HttpEntity<?> request(UUID user, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-User-Id", user.toString());
        headers.setContentType(MediaType.APPLICATION_JSON);
        return new HttpEntity<>(body, headers);
    }

    private static void parallel(int count, IntConsumer action) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(8)) {
            List<Future<?>> tasks = new ArrayList<>();
            for (int index = 0; index < count; index++) {
                int current = index;
                tasks.add(executor.submit(() -> {
                    start.await();
                    action.accept(current);
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> task : tasks) {
                task.get(45, TimeUnit.SECONDS);
            }
        }
    }
}
