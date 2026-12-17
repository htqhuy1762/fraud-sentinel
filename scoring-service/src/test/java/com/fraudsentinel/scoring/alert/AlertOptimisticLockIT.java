package com.fraudsentinel.scoring.alert;

import com.fraudsentinel.scoring.TestcontainersConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Import(TestcontainersConfig.class)
class AlertOptimisticLockIT {

    @Autowired AlertRepository repository;
    @Autowired AlertAuditRepository audits;
    @Autowired AlertCaseService caseService;
    @Autowired PlatformTransactionManager txManager;

    // Analyst bấm "resolve" hai lần cùng lúc. Chạy chồng nhau → @Version chặn bên commit sau;
    // chạy lần lượt → bên sau thấy trạng thái đã kết luận. Cả hai cách: đúng một lần thành công, một dòng audit.
    @Test
    void concurrent_double_resolve_succeeds_once_and_is_audited_once() throws Exception {
        Long id = repository.save(AlertWorkflowTest.newAlert()).getId();
        caseService.assign(id, "alice");

        CountDownLatch start = new CountDownLatch(1);
        List<RuntimeException> failures = new CopyOnWriteArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < 2; i++) {
                pool.submit(() -> {
                    start.await();
                    try {
                        caseService.resolve(id, "alice", AlertStatus.FALSE_POSITIVE, "double click");
                    } catch (RuntimeException e) {
                        failures.add(e);
                    }
                    return null;
                });
            }
            start.countDown();
        }

        assertEquals(1, failures.size(), () -> "failures: " + failures);
        assertTrue(failures.get(0) instanceof ObjectOptimisticLockingFailureException
                || failures.get(0) instanceof AlertStateException, () -> "unexpected: " + failures.get(0));
        long resolved = audits.findByAlertIdOrderByCreatedAtAsc(id).stream()
                .filter(e -> "RESOLVED".equals(e.getAction()))
                .count();
        assertEquals(1, resolved);
    }

    @Test
    void second_analyst_with_stale_copy_is_rejected() {
        Long id = repository.save(AlertWorkflowTest.newAlert()).getId();

        TransactionTemplate tx = new TransactionTemplate(txManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        assertThrows(ObjectOptimisticLockingFailureException.class, () ->
                tx.executeWithoutResult(aliceTx -> {
                    // Alice mở case: đọc version 0, thấy OPEN
                    Alert alicesCopy = repository.findById(id).orElseThrow();

                    // Trong lúc đó Bob nhận case trong transaction riêng và commit trước → version 1
                    tx.executeWithoutResult(bobTx ->
                            repository.findById(id).orElseThrow().assign("bob", Instant.now()));

                    // Alice vẫn thấy OPEN trên bản cũ của mình, nên assign() không báo lỗi...
                    alicesCopy.assign("alice", Instant.now());
                    // ...nhưng lúc commit: UPDATE ... WHERE version = 0 → 0 dòng → exception
                }));

        assertEquals("bob", repository.findById(id).orElseThrow().getAssignee());
    }
}