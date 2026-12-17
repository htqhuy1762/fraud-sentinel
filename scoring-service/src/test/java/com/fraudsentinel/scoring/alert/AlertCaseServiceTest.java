package com.fraudsentinel.scoring.alert;

import com.fraudsentinel.scoring.Fakes;
import com.fraudsentinel.scoring.common.InvalidInputException;
import com.fraudsentinel.scoring.domain.Decision;
import com.fraudsentinel.scoring.domain.FraudConfirmedEvent;
import com.fraudsentinel.scoring.domain.RuleAlertEvent;
import com.fraudsentinel.scoring.domain.ScoreResult;
import com.fraudsentinel.scoring.domain.Stage;
import com.fraudsentinel.scoring.domain.Transaction;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/**
 * Kiểm phần việc của service quanh entity: audit, event, và "chuyển trạng thái sai thì không có tác dụng phụ".
 * Optimistic lock (@Version) chỉ có khi chạy với JPA thật, xem AlertOptimisticLockIT.
 */
class AlertCaseServiceTest {

    private static final Instant CREATED = Instant.parse("2026-12-17T02:00:00Z");
    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");

    private final Map<Long, Alert> alertTable = new HashMap<>();
    private final List<AlertAuditEntry> auditTable = new ArrayList<>();
    private final List<Object> published = new ArrayList<>();
    private long nextId = 1;

    private final AlertRepository alerts = Fakes.repository(AlertRepository.class, (method, args) ->
            switch (method) {
                case "save" -> {
                    Alert alert = (Alert) args[0];
                    if (alert.getId() == null) {
                        Fakes.setField(alert, "id", nextId++);
                    }
                    alertTable.put(alert.getId(), alert);
                    yield alert;
                }
                case "findById" -> Optional.ofNullable(alertTable.get((Long) args[0]));
                default -> throw new UnsupportedOperationException(method);
            });

    private final AlertAuditRepository audits = Fakes.repository(AlertAuditRepository.class, (method, args) ->
            switch (method) {
                case "save" -> {
                    auditTable.add((AlertAuditEntry) args[0]);
                    yield args[0];
                }
                case "findByAlertIdOrderByCreatedAtAsc" -> auditTable.stream()
                        .filter(e -> e.getAlertId().equals(args[0]))
                        .sorted(Comparator.comparing(AlertAuditEntry::getCreatedAt))
                        .toList();
                default -> throw new UnsupportedOperationException(method);
            });

    private final AlertCaseService service =
            new AlertCaseService(alerts, audits, Clock.fixed(NOW, ZoneOffset.UTC), published::add);

    private Long openAlert() {
        Transaction txn = new Transaction("T" + nextId, "ACC1", new BigDecimal("60000000"), "VND",
                "MOBILE", "ACC2", "DEV1", "1.1.1.1", CREATED);
        ScoreResult result = new ScoreResult(txn.txnId(), 60, Decision.REVIEW, List.of("AMT_HIGH"));
        return service.open(new RuleAlertEvent(txn, result, Stage.INLINE, null, CREATED)).getId();
    }

    private Long alertInReviewBy(String analyst) {
        Long id = openAlert();
        service.assign(id, analyst);
        return id;
    }

    // ---------- happy path ----------

    @Test
    void open_puts_the_alert_in_the_queue_and_audits_creation_by_system() {
        Long id = openAlert();

        assertThat(alertTable.get(id).getStatus()).isEqualTo(AlertStatus.OPEN);
        assertThat(service.history(id)).containsExactly(
                new AuditEntryView("CREATED", null, AlertStatus.OPEN, AlertCaseService.SYSTEM, null, CREATED));
    }

    @Test
    void assign_moves_the_alert_to_review_and_audits_the_analyst() {
        Long id = openAlert();

        AlertView view = service.assign(id, "alice");

        assertThat(view.status()).isEqualTo(AlertStatus.IN_REVIEW);
        assertThat(view.assignee()).isEqualTo("alice");
        assertThat(view.assignedAt()).isEqualTo(NOW);
        assertThat(service.history(id)).last().isEqualTo(
                new AuditEntryView("ASSIGNED", AlertStatus.OPEN, AlertStatus.IN_REVIEW, "alice", null, NOW));
    }

    @Test
    void release_returns_the_alert_to_the_queue() {
        Long id = alertInReviewBy("alice");

        AlertView view = service.release(id, "alice");

        assertThat(view.status()).isEqualTo(AlertStatus.OPEN);
        assertThat(view.assignee()).isNull();
        assertThat(service.history(id)).extracting(AuditEntryView::action)
                .containsExactly("CREATED", "ASSIGNED", "RELEASED");
    }

    @Test
    void confirming_fraud_publishes_one_event_with_receiver_device_and_ip() {
        Long id = alertInReviewBy("alice");

        AlertView view = service.resolve(id, "alice", AlertStatus.CONFIRMED_FRAUD, "mule confirmed");

        assertThat(view.status()).isEqualTo(AlertStatus.CONFIRMED_FRAUD);
        assertThat(view.resolvedAt()).isEqualTo(NOW);
        assertThat(published).containsExactly(
                new FraudConfirmedEvent(id, "ACC1", "ACC2", "DEV1", "1.1.1.1", "alice"));
        assertThat(service.history(id)).last().isEqualTo(new AuditEntryView(
                "RESOLVED", AlertStatus.IN_REVIEW, AlertStatus.CONFIRMED_FRAUD, "alice", "mule confirmed", NOW));
    }

    @Test
    void false_positive_publishes_nothing() {
        Long id = alertInReviewBy("alice");

        service.resolve(id, "alice", AlertStatus.FALSE_POSITIVE, "known payee");

        assertThat(published).isEmpty();
        assertThat(alertTable.get(id).getStatus()).isEqualTo(AlertStatus.FALSE_POSITIVE);
    }

    // ---------- chuyển trạng thái sai: ném lỗi, không audit, không event, trạng thái giữ nguyên ----------

    @Test
    void resolving_an_alert_nobody_reviews_is_rejected_without_side_effects() {
        Long id = openAlert();

        assertRejectedWithoutSideEffects(id, AlertStatus.OPEN, AlertStateException.class,
                () -> service.resolve(id, "alice", AlertStatus.CONFIRMED_FRAUD, null));
    }

    @Test
    void only_the_assignee_can_resolve() {
        Long id = alertInReviewBy("alice");

        assertRejectedWithoutSideEffects(id, AlertStatus.IN_REVIEW, NotAssigneeException.class,
                () -> service.resolve(id, "bob", AlertStatus.CONFIRMED_FRAUD, null));
    }

    @Test
    void outcome_must_be_a_final_status() {
        Long id = alertInReviewBy("alice");

        assertRejectedWithoutSideEffects(id, AlertStatus.IN_REVIEW, InvalidInputException.class,
                () -> service.resolve(id, "alice", AlertStatus.OPEN, null));
    }

    @Test
    void a_resolved_alert_cannot_be_resolved_again_so_fraud_is_confirmed_once() {
        Long id = alertInReviewBy("alice");
        service.resolve(id, "alice", AlertStatus.CONFIRMED_FRAUD, null);
        published.clear();

        assertRejectedWithoutSideEffects(id, AlertStatus.CONFIRMED_FRAUD, AlertStateException.class,
                () -> service.resolve(id, "alice", AlertStatus.FALSE_POSITIVE, null));
    }

    @Test
    void an_alert_in_review_cannot_be_taken_by_another_analyst() {
        Long id = alertInReviewBy("alice");

        assertRejectedWithoutSideEffects(id, AlertStatus.IN_REVIEW, AlertStateException.class,
                () -> service.assign(id, "bob"));
        assertThat(alertTable.get(id).getAssignee()).isEqualTo("alice");
    }

    @Test
    void only_the_assignee_can_release() {
        Long id = alertInReviewBy("alice");

        assertRejectedWithoutSideEffects(id, AlertStatus.IN_REVIEW, NotAssigneeException.class,
                () -> service.release(id, "bob"));
    }

    @Test
    void unknown_alert_is_not_found() {
        assertThatThrownBy(() -> service.assign(404L, "alice")).isInstanceOf(AlertNotFoundException.class);
        assertThatThrownBy(() -> service.resolve(404L, "alice", AlertStatus.FALSE_POSITIVE, null))
                .isInstanceOf(AlertNotFoundException.class);
        assertThatThrownBy(() -> service.history(404L)).isInstanceOf(AlertNotFoundException.class);
        assertThat(published).isEmpty();
    }

    @Test
    void history_only_lists_entries_of_the_requested_alert() {
        Long first = alertInReviewBy("alice");
        Long second = openAlert();

        assertThat(service.history(first)).extracting(AuditEntryView::action, AuditEntryView::actor)
                .containsExactly(tuple("CREATED", AlertCaseService.SYSTEM), tuple("ASSIGNED", "alice"));
        assertThat(service.history(second)).hasSize(1);
    }

    private void assertRejectedWithoutSideEffects(Long id, AlertStatus expectedStatus,
                                                  Class<? extends RuntimeException> expectedError,
                                                  Runnable action) {
        int auditsBefore = auditTable.size();

        assertThatThrownBy(action::run).isInstanceOf(expectedError);

        assertThat(auditTable).hasSize(auditsBefore);
        assertThat(published).isEmpty();
        assertThat(alertTable.get(id).getStatus()).isEqualTo(expectedStatus);
    }
}
