package com.docpilot.persistence;

import com.docpilot.persistence.testsupport.PostgresIntegrationTest;
import com.docpilot.domain.Communication;
import com.docpilot.domain.CommunicationStatus;
import com.docpilot.domain.Document;
import com.docpilot.domain.DocumentStatus;
import com.docpilot.domain.testsupport.DomainFixtures;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OptimisticLockingConcurrencyTest extends PostgresIntegrationTest {

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private CommunicationRepository communicationRepository;

    @Test
    @DisplayName("DOD Optimistic Locking: Concurrent update on Document throws ObjectOptimisticLockingFailureException and prevents lost updates")
    void shouldPreventLostUpdateOnDocumentViaOptimisticLocking() {
        Document doc = documentRepository.saveAndFlush(DomainFixtures.uploadedDocument("concurrency-spec.pdf"));
        UUID docId = doc.getId();
        assertThat(doc.getVersion()).isEqualTo(0L);

        // Simulate two separate transactions reading the same Document at version 0
        Document tx1Doc = documentRepository.findById(docId).orElseThrow();
        Document tx2Doc = documentRepository.findById(docId).orElseThrow();

        assertThat(tx1Doc.getVersion()).isEqualTo(0L);
        assertThat(tx2Doc.getVersion()).isEqualTo(0L);

        // Transaction 1 updates and commits first -> version increments to 1
        tx1Doc.startProcessing();
        documentRepository.saveAndFlush(tx1Doc);

        Document committed = documentRepository.findById(docId).orElseThrow();
        assertThat(committed.getVersion()).isEqualTo(1L);
        assertThat(committed.getStatus()).isEqualTo(DocumentStatus.PROCESSING);

        // Transaction 2 attempts to update with stale version 0 -> MUST fail
        tx2Doc.markFailed("stale writer");
        assertThatThrownBy(() -> documentRepository.saveAndFlush(tx2Doc))
                .isInstanceOf(ObjectOptimisticLockingFailureException.class);

        // Verify that Transaction 1's update was NOT lost or overwritten
        Document finalDoc = documentRepository.findById(docId).orElseThrow();
        assertThat(finalDoc.getStatus()).isEqualTo(DocumentStatus.PROCESSING);
        assertThat(finalDoc.getVersion()).isEqualTo(1L);
    }

    @Test
    @DisplayName("DOD Optimistic Locking: Concurrent update on Communication throws ObjectOptimisticLockingFailureException and prevents lost updates")
    void shouldPreventLostUpdateOnCommunicationViaOptimisticLocking() {
        Document doc = documentRepository.saveAndFlush(DomainFixtures.readyDocument("policy.pdf"));
        Communication comm = communicationRepository.saveAndFlush(DomainFixtures.emailDraft(doc));
        UUID commId = comm.getId();
        assertThat(comm.getVersion()).isEqualTo(0L);

        // Two transactions read stale version 0
        Communication tx1Comm = communicationRepository.findById(commId).orElseThrow();
        Communication tx2Comm = communicationRepository.findById(commId).orElseThrow();

        // Transaction 1 approves and commits
        tx1Comm.approve(Instant.now(), DomainFixtures.FIXTURE_OWNER_ID);
        communicationRepository.saveAndFlush(tx1Comm);

        Communication afterTx1 = communicationRepository.findById(commId).orElseThrow();
        assertThat(afterTx1.getVersion()).isEqualTo(1L);
        assertThat(afterTx1.getStatus()).isEqualTo(CommunicationStatus.APPROVED);

        // Transaction 2 rejects the stale copy -> MUST fail instead of overwriting the approval
        tx2Comm.reject();
        assertThatThrownBy(() -> communicationRepository.saveAndFlush(tx2Comm))
                .isInstanceOf(ObjectOptimisticLockingFailureException.class);

        Communication finalComm = communicationRepository.findById(commId).orElseThrow();
        assertThat(finalComm.getStatus()).isEqualTo(CommunicationStatus.APPROVED);
        assertThat(finalComm.getVersion()).isEqualTo(1L);
    }

    @Test
    @DisplayName("DOD Optimistic Locking: Multi-threaded simultaneous update produces exactly 1 winner and 1 optimistic lock conflict")
    void shouldHandleMultiThreadedConcurrentUpdatesSafely() throws InterruptedException {
        Document savedDoc = documentRepository.saveAndFlush(DomainFixtures.uploadedDocument("multithread-test.pdf"));
        UUID docId = savedDoc.getId();

        int threadCount = 2;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch readyLatch = new CountDownLatch(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(threadCount);

        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger conflictCount = new AtomicInteger(0);

        for (int i = 0; i < threadCount; i++) {
            final int threadId = i;
            executor.submit(() -> {
                try {
                    // Both threads load the initial entity at version 0
                    Document myDoc = documentRepository.findById(docId).orElseThrow();
                    readyLatch.countDown(); // signal entity loaded
                    startLatch.await(); // Wait for simultaneous release

                    if (threadId == 0) {
                        myDoc.startProcessing();
                    } else {
                        myDoc.markFailed("concurrent writer");
                    }
                    documentRepository.saveAndFlush(myDoc);
                    successCount.incrementAndGet();
                } catch (ObjectOptimisticLockingFailureException ex) {
                    conflictCount.incrementAndGet();
                } catch (Exception e) {
                    // unexpected
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        readyLatch.await(); // Ensure both threads loaded version 0
        startLatch.countDown(); // Fire both threads concurrently
        doneLatch.await();
        executor.shutdown();

        assertThat(successCount.get()).isEqualTo(1);
        assertThat(conflictCount.get()).isEqualTo(1);

        Document finalDoc = documentRepository.findById(docId).orElseThrow();
        assertThat(finalDoc.getVersion()).isEqualTo(1L);
    }
}
