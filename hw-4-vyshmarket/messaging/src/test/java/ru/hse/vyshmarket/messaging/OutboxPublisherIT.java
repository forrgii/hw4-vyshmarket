package ru.hse.vyshmarket.messaging;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@Testcontainers
class OutboxPublisherIT {
    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:17-alpine");
    private JdbcTemplate jdbc;
    private ConfirmedPublisher transport;
    private OutboxPublisher publisher;

    @BeforeEach
    void setup() {
        var source = new DriverManagerDataSource(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
        jdbc = new JdbcTemplate(source);
        jdbc.execute("DROP TABLE IF EXISTS outbox_events");
        jdbc.execute("CREATE TABLE outbox_events(id UUID PRIMARY KEY, routing_key TEXT NOT NULL, payload TEXT NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT now(), published_at TIMESTAMPTZ)");
        transport = mock(ConfirmedPublisher.class);
        publisher = new OutboxPublisher(jdbc, new TransactionTemplate(new DataSourceTransactionManager(source)), transport);
    }

    @Test
    void failedOrTimedOutPublishDoesNotLoseOutboxRecord() {
        UUID id = insert();
        doThrow(new IllegalStateException("No broker confirm")).when(transport).publish(any(), anyString(), anyString());
        assertThrows(IllegalStateException.class, publisher::publishOne);
        assertNull(jdbc.queryForObject("SELECT published_at FROM outbox_events WHERE id=?", Object.class, id));
        doNothing().when(transport).publish(any(), anyString(), anyString());
        assertTrue(publisher.publishOne());
        assertNotNull(jdbc.queryForObject("SELECT published_at FROM outbox_events WHERE id=?", Object.class, id));
        assertFalse(publisher.publishOne());
    }

    @Test
    void replayAfterLostDatabaseCheckpointKeepsTheSameEventId() {
        UUID id = insert();
        assertTrue(publisher.publishOne());
        jdbc.update("UPDATE outbox_events SET published_at=NULL WHERE id=?", id);
        assertTrue(publisher.publishOne());
        verify(transport, times(2)).publish(eq(id), eq("payment.requested"), eq("{}"));
    }

    @Test
    void concurrentDispatchersDoNotPublishTheSameLockedRow() throws Exception {
        for (int i = 0; i < 20; i++) insert();
        AtomicInteger sent = new AtomicInteger();
        doAnswer(invocation -> { sent.incrementAndGet(); return null; }).when(transport).publish(any(), anyString(), anyString());
        try (var pool = Executors.newFixedThreadPool(4)) {
            for (int i = 0; i < 4; i++) pool.submit(() -> { while (publisher.publishOne()) { } });
            pool.shutdown();
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
        }
        assertEquals(20, sent.get());
        assertEquals(20, jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE published_at IS NOT NULL", Integer.class));
    }

    private UUID insert() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO outbox_events(id,routing_key,payload) VALUES(?, 'payment.requested', '{}')", id);
        return id;
    }
}
