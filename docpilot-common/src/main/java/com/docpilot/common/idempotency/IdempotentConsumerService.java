package com.docpilot.common.idempotency;

import com.docpilot.common.domain.ProcessedEvent;
import com.docpilot.common.repository.ProcessedEventRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;

/**
 * Idempotent-consumer support (finding F-07).
 *
 * <p>The guarantee comes from {@link #claim}: the {@code processed_events} row is inserted <b>inside the same
 * transaction</b> as the consumer's business changes. The primary key {@code (consumer_name, event_id)} plus
 * {@code ON CONFLICT DO NOTHING} make a second claim insert nothing, and if the business work rolls back, the claim
 * rolls back with it. {@link #isAlreadyProcessed} is only a cheap early exit to avoid repeating expensive work.
 *
 * <p>Rows older than {@code docpilot.idempotency.retention} (default 30 days, longer than Kafka's default 7-day
 * retention) are purged: an event that old can no longer be redelivered.
 */
@Slf4j
@Service
public class IdempotentConsumerService {

    private final ProcessedEventRepository processedEventRepository;
    private final TransactionTemplate transactionTemplate;
    private final Duration retention;

    public IdempotentConsumerService(ProcessedEventRepository processedEventRepository,
                                     PlatformTransactionManager transactionManager,
                                     @Value("${docpilot.idempotency.retention:P30D}") Duration retention) {
        this.processedEventRepository = processedEventRepository;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.retention = retention;
    }

    @Transactional(readOnly = true)
    public boolean isAlreadyProcessed(String eventId, String consumerName) {
        if (eventId == null || consumerName == null) {
            return false;
        }
        return processedEventRepository.existsByEventIdAndConsumerName(eventId, consumerName);
    }

    /**
     * Records the event as processed within the caller's transaction.
     *
     * @throws DuplicateEventException if the event was already processed (the caller's transaction must roll back)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void claim(String eventId, String consumerName) {
        if (!tryClaim(eventId, consumerName)) {
            throw new DuplicateEventException(eventId, consumerName, null);
        }
    }

    /**
     * Records the event as processed within the caller's transaction.
     *
     * @return false if it was already recorded (nothing changed, the transaction stays usable)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean tryClaim(String eventId, String consumerName) {
        if (eventId == null || consumerName == null) {
            throw new IllegalArgumentException("eventId and consumerName are required");
        }
        return processedEventRepository.insertIfAbsent(consumerName, eventId, Instant.now()) == 1;
    }

    /**
     * Runs {@code action} and records the event in one transaction, unless it was already processed.
     *
     * @return true if the action ran, false if the event was a duplicate
     */
    public boolean executeIfNew(String eventId, String consumerName, Runnable action) {
        if (isAlreadyProcessed(eventId, consumerName)) {
            log.info("Skipping already processed event [{}] for consumer [{}]", eventId, consumerName);
            return false;
        }
        try {
            transactionTemplate.executeWithoutResult(status -> {
                claim(eventId, consumerName);
                action.run();
            });
            return true;
        } catch (DuplicateEventException e) {
            log.info("Concurrent duplicate of event [{}] for consumer [{}] skipped", eventId, consumerName);
            return false;
        }
    }

    @Transactional
    public void reset(String eventId, String consumerName) {
        processedEventRepository.deleteById(new ProcessedEvent.Key(consumerName, eventId));
    }

    /** Deletes processed-event markers older than the retention period. */
    @Scheduled(fixedDelayString = "${docpilot.idempotency.cleanup.fixed-delay-ms:3600000}",
            initialDelayString = "${docpilot.idempotency.cleanup.initial-delay-ms:120000}")
    public int purgeExpired() {
        Integer result = transactionTemplate.execute(status ->
                processedEventRepository.deleteProcessedBefore(Instant.now().minus(retention)));
        int deleted = result != null ? result : 0;
        if (deleted > 0) {
            log.info("Purged {} processed-event markers older than {}", deleted, retention);
        }
        return deleted;
    }
}
