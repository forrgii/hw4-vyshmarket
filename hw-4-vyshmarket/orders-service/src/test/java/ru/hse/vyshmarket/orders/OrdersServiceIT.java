package ru.hse.vyshmarket.orders;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hse.vyshmarket.contract.OrderStatus;
import ru.hse.vyshmarket.contract.OrderView;
import ru.hse.vyshmarket.contract.PaymentCompleted;
import ru.hse.vyshmarket.contract.PaymentRequested;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
@SpringBootTest(properties = {
        "app.outbox.enabled=false",
        "spring.rabbitmq.host=127.0.0.1",
        "spring.rabbitmq.port=1",
        "spring.rabbitmq.listener.simple.auto-startup=false",
        "management.health.rabbit.enabled=false"
})
@AutoConfigureMockMvc
class OrdersServiceIT {
    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>(
            System.getProperty("test.postgres.image", "postgres:17-alpine"))
            .withDatabaseName("orders").withUsername("orders").withPassword("orders");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
    }

    @Autowired
    OrderService orders;
    @Autowired
    PaymentResultListener listener;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PlatformTransactionManager transactions;
    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @MockitoSpyBean
    RabbitTemplate rabbit;

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM outbox_events");
        jdbc.update("DELETE FROM orders");
        clearInvocations(rabbit);
    }

    @Test
    void commitsOrderAndPaymentRequestWithoutContactingUnavailableBroker() throws Exception {
        UUID user = UUID.randomUUID();
        var response = mvc.perform(post("/orders").header("X-User-Id", user)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":42.50,\"description\":\"Книга\"}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("NEW"))
                .andReturn().getResponse();
        OrderView order = mapper.readValue(response.getContentAsByteArray(), OrderView.class);
        assertEquals(order, orders.find(user, order.id()));
        assertEquals(1, count("orders"));
        assertEquals(1, count("outbox_events"));
        assertEquals("payment.requested", jdbc.queryForObject("SELECT routing_key FROM outbox_events", String.class));
        PaymentRequested requested = mapper.readValue(jdbc.queryForObject("SELECT payload FROM outbox_events", String.class),
                PaymentRequested.class);
        assertEquals(order.id(), requested.orderId());
        assertEquals(user, requested.userId());
        assertEquals(4250, requested.amountMinor());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE published_at IS NOT NULL", Integer.class));
        verifyNoInteractions(rabbit);
    }

    @Test
    void rollsBackBothRowsWhenOuterTransactionRollsBack() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            orders.create(UUID.randomUUID(), BigDecimal.TEN, "Книга");
            assertEquals(1, count("orders"));
            assertEquals(1, count("outbox_events"));
            status.setRollbackOnly();
        });
        assertEquals(0, count("orders"));
        assertEquals(0, count("outbox_events"));
    }

    @Test
    void doesNotLeaveOrderWhenOutboxInsertFails() {
        jdbc.execute("ALTER TABLE outbox_events ADD CONSTRAINT reject_test_payment CHECK (routing_key <> 'payment.requested')");
        try {
            assertThrows(DataAccessException.class,
                    () -> orders.create(UUID.randomUUID(), BigDecimal.TEN, "Книга"));
            assertEquals(0, count("orders"));
            assertEquals(0, count("outbox_events"));
        } finally {
            jdbc.execute("ALTER TABLE outbox_events DROP CONSTRAINT reject_test_payment");
        }
    }

    @Test
    void isolatesUsersInListAndSingleOrderEndpoints() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        OrderView order = orders.create(owner, BigDecimal.TEN, "Книга");
        mvc.perform(get("/orders").header("X-User-Id", owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        mvc.perform(get("/orders").header("X-User-Id", stranger))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/orders/{id}", order.id()).header("X-User-Id", stranger))
                .andExpect(status().isNotFound());
        mvc.perform(get("/orders/{id}", order.id()).header("X-User-Id", owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(order.id().toString()));
    }

    @Test
    void duplicatePaymentCannotRepeatOrReverseTerminalTransition() throws Exception {
        UUID user = UUID.randomUUID();
        OrderView order = orders.create(user, BigDecimal.TEN, "Книга");
        PaymentCompleted paid = result(order, true, "PAID");
        listener.receive(new Message(mapper.writeValueAsBytes(paid)));
        OrderView terminal = orders.find(user, order.id());
        listener.receive(new Message(mapper.writeValueAsBytes(paid)));
        assertEquals(terminal, orders.find(user, order.id()));
        assertEquals(OrderStatus.FINISHED, terminal.status());
        assertThrows(InvalidPaymentEvent.class,
                () -> orders.applyPayment(result(order, false, "INSUFFICIENT_FUNDS")));
        assertEquals(terminal, orders.find(user, order.id()));
        assertEquals(1, count("outbox_events"));
    }

    @Test
    void cancellationIsStableAndWrongPaymentMetadataCannotModifyNewOrder() throws Exception {
        UUID user = UUID.randomUUID();
        OrderView order = orders.create(user, BigDecimal.TEN, "Книга");
        PaymentCompleted wrongUser = new PaymentCompleted(UUID.randomUUID(), order.id(), UUID.randomUUID(),
                1000, true, "PAID", Instant.now());
        assertThrows(InvalidPaymentEvent.class, () -> orders.applyPayment(wrongUser));
        PaymentCompleted wrongAmount = new PaymentCompleted(UUID.randomUUID(), order.id(), user,
                999, true, "PAID", Instant.now());
        assertThrows(InvalidPaymentEvent.class, () -> orders.applyPayment(wrongAmount));
        assertEquals(OrderStatus.NEW, orders.find(user, order.id()).status());
        PaymentCompleted failure = result(order, false, "ACCOUNT_NOT_FOUND");
        listener.receive(new Message(mapper.writeValueAsBytes(failure)));
        OrderView cancelled = orders.find(user, order.id());
        listener.receive(new Message(mapper.writeValueAsBytes(failure)));
        assertEquals(cancelled, orders.find(user, order.id()));
        assertEquals(OrderStatus.CANCELLED, cancelled.status());
    }

    @Test
    void concurrentDuplicateDeliveriesProduceOneStableTerminalOrder() throws Exception {
        UUID user = UUID.randomUUID();
        OrderView order = orders.create(user, BigDecimal.TEN, "Книга");
        PaymentCompleted event = result(order, true, "PAID");
        try (var workers = Executors.newFixedThreadPool(4)) {
            var first = workers.submit(() -> orders.applyPayment(event));
            var second = workers.submit(() -> orders.applyPayment(event));
            var third = workers.submit(() -> orders.applyPayment(event));
            var fourth = workers.submit(() -> orders.applyPayment(event));
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
            third.get(10, TimeUnit.SECONDS);
            fourth.get(10, TimeUnit.SECONDS);
        }
        OrderView terminal = orders.find(user, order.id());
        assertEquals(OrderStatus.FINISHED, terminal.status());
        assertEquals("PAID", terminal.paymentReason());
        assertEquals(1, count("orders"));
        assertEquals(1, count("outbox_events"));
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    private static PaymentCompleted result(OrderView order, boolean successful, String reason) {
        return new PaymentCompleted(UUID.randomUUID(), order.id(), order.userId(),
                order.amount().movePointRight(2).longValueExact(), successful, reason, Instant.now());
    }
}
