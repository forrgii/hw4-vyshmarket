package ru.hse.vyshmarket.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.PropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;

@Configuration
@EnableScheduling
@PropertySource("classpath:market-messaging.properties")
public class MessagingConfiguration {
    @Bean
    Declarables topology() {
        var events = new DirectExchange(MarketTopology.EXCHANGE, true, false);
        var dead = new DirectExchange(MarketTopology.DEAD_EXCHANGE, true, false);
        Queue requests = QueueBuilder.durable(MarketTopology.REQUEST_QUEUE)
                .deadLetterExchange(MarketTopology.DEAD_EXCHANGE).deadLetterRoutingKey(MarketTopology.REQUEST_QUEUE).build();
        Queue results = QueueBuilder.durable(MarketTopology.RESULT_QUEUE)
                .deadLetterExchange(MarketTopology.DEAD_EXCHANGE).deadLetterRoutingKey(MarketTopology.RESULT_QUEUE).build();
        Queue deadRequests = QueueBuilder.durable(MarketTopology.REQUEST_QUEUE + ".dlq").build();
        Queue deadResults = QueueBuilder.durable(MarketTopology.RESULT_QUEUE + ".dlq").build();
        return new Declarables(events, dead, requests, results, deadRequests, deadResults,
                BindingBuilder.bind(requests).to(events).with(MarketTopology.REQUEST_KEY),
                BindingBuilder.bind(results).to(events).with(MarketTopology.RESULT_KEY),
                BindingBuilder.bind(deadRequests).to(dead).with(MarketTopology.REQUEST_QUEUE),
                BindingBuilder.bind(deadResults).to(dead).with(MarketTopology.RESULT_QUEUE));
    }

    @Bean
    OutboxWriter outboxWriter(JdbcTemplate jdbc, ObjectMapper mapper) {
        return new OutboxWriter(jdbc, mapper);
    }

    @Bean
    ConfirmedPublisher confirmedPublisher(RabbitTemplate rabbit,
            @Value("${app.outbox.confirm-timeout:3s}") Duration timeout) {
        rabbit.setMandatory(true);
        return new ConfirmedPublisher(rabbit, timeout);
    }

    @Bean
    @ConditionalOnProperty(name = "app.outbox.enabled", havingValue = "true", matchIfMissing = true)
    OutboxPublisher outboxPublisher(JdbcTemplate jdbc, PlatformTransactionManager transactions,
                                   ConfirmedPublisher publisher) {
        return new OutboxPublisher(jdbc, new TransactionTemplate(transactions), publisher);
    }
}
