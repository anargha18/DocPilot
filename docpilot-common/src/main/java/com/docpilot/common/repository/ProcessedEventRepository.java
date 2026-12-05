package com.docpilot.common.repository;

import com.docpilot.common.domain.ProcessedEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;

@Repository
public interface ProcessedEventRepository extends JpaRepository<ProcessedEvent, ProcessedEvent.Key> {

    /**
     * Records the event for the consumer unless already recorded. A concurrent insert of the same key waits for the
     * other transaction and then inserts nothing, so the caller sees 0 instead of a constraint violation that would
     * abort its transaction.
     *
     * @return 1 if inserted, 0 if the event was already processed by this consumer
     */
    @Modifying
    @Query(value = """
            INSERT INTO processed_events (consumer_name, event_id, processed_at)
            VALUES (:consumerName, :eventId, :processedAt)
            ON CONFLICT (consumer_name, event_id) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("consumerName") String consumerName, @Param("eventId") String eventId,
                       @Param("processedAt") Instant processedAt);

    default boolean existsByEventIdAndConsumerName(String eventId, String consumerName) {
        return existsById(new ProcessedEvent.Key(consumerName, eventId));
    }

    /** Used by DLQ replay: forget the event for every consumer so it is processed again. */
    @Modifying
    @Query("delete from ProcessedEvent p where p.id.eventId = :eventId")
    int deleteByEventId(@Param("eventId") String eventId);

    @Modifying
    @Query("delete from ProcessedEvent p where p.processedAt < :cutoff")
    int deleteProcessedBefore(@Param("cutoff") Instant cutoff);
}
