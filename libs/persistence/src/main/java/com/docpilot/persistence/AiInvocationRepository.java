package com.docpilot.persistence;

import com.docpilot.domain.AiInvocation;
import com.docpilot.domain.AiOperation;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Repository
public interface AiInvocationRepository extends JpaRepository<AiInvocation, UUID> {

    /** Totals per operation and model since {@code since}. */
    record UsageRow(AiOperation operation, String model, long calls, long failures, Long tokensIn, Long tokensOut,
                    BigDecimal costUsd, Double avgLatencyMs) {
    }

    @Query("""
            select new com.docpilot.persistence.AiInvocationRepository$UsageRow(
                i.operation, i.model, count(i),
                sum(case when i.outcome = com.docpilot.domain.AiInvocation.Outcome.FAILED then 1L else 0L end),
                sum(i.tokensIn), sum(i.tokensOut), sum(i.costUsd), avg(i.latencyMs))
            from AiInvocation i
            where i.createdAt >= :since
            group by i.operation, i.model
            order by i.operation, i.model
            """)
    List<UsageRow> usageSince(@Param("since") Instant since);

    @Query("select i from AiInvocation i where i.outcome = com.docpilot.domain.AiInvocation.Outcome.FAILED "
            + "and i.createdAt >= :since order by i.createdAt desc")
    List<AiInvocation> recentFailures(@Param("since") Instant since, Pageable page);

    List<AiInvocation> findByDocumentIdOrderByCreatedAtAsc(UUID documentId);

    List<AiInvocation> findByCommunicationIdOrderByCreatedAtAsc(UUID communicationId);
}
