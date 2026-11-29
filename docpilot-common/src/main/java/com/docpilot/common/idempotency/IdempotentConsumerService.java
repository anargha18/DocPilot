package com.docpilot.common.idempotency;

import com.docpilot.common.domain.ProcessedEvent;
import com.docpilot.common.repository.ProcessedEventRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;

/**
 * Idempotent-consumer support (finding F-07).
 *
 * <p>The guarantee comes from {@link #claim}: the {@code processed_events} row is inserted <b>inside the same
 * transaction</b> as the consumer's business changes. The unique key {@code (event_id, consumer_name)} makes a
 * second claim fail, and if the business work rolls back, the claim rolls back with it. {@link #isAlreadyProcessed}
 * is only a cheap early exit to avoid repeating expensive work; it is not relied on for correctness.
 */
@Slf4j
@Service
public class IdempotentConsumerService {

    private final ProcessedEventRepository processedEventRepository;
    private final TransactionTemplate transactionTemplate;

    public IdempotentConsumerService(ProcessedEventRepository processedEventRepository,
                                     PlatformTransactionManager transactionManager) {
        this.processedEventRepository = processedEventRepository;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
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
        insert(eventId, consumerName);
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
                insert(eventId, consumerName);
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
        processedEventRepository.deleteByEventIdAndConsumerName(eventId, consumerName);
    }

    private void insert(String eventId, String consumerName) {
        if (eventId == null || consumerName == null) {
            throw new IllegalArgumentException("eventId and consumerName are required");
        }
        try {
            processedEventRepository.saveAndFlush(ProcessedEvent.builder()
                    .eventId(eventId)
                    .consumerName(consumerName)
                    .processedAt(Instant.now())
                    .build());
        } catch (DataIntegrityViolationException e) {
            throw new DuplicateEventException(eventId, consumerName, e);
        }
    }
}
