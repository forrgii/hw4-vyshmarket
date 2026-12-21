package ru.hse.vyshmarket.payments;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.inbox.enabled", havingValue = "true", matchIfMissing = true)
final class InboxWorker {
    private static final Logger LOG = LoggerFactory.getLogger(InboxWorker.class);
    private final PaymentProcessor processor;

    InboxWorker(PaymentProcessor processor) {
        this.processor = processor;
    }

    @Scheduled(fixedDelayString = "${app.inbox.delay:300}")
    public void drain() {
        try {
            for (int count = 0; count < 50 && processor.processNext(); count++) {
                // Каждое событие фиксируется отдельно, чтобы не удерживать блокировки на всю очередь.
            }
        } catch (Exception exception) {
            LOG.error("Payment inbox processing failed; transaction rolled back and will be retried", exception);
        }
    }
}
