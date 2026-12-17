package com.fraudsentinel.scoring.scoring;

import com.fraudsentinel.scoring.config.FraudProperties;
import com.fraudsentinel.scoring.domain.Decision;
import com.fraudsentinel.scoring.domain.RuleAlertEvent;
import com.fraudsentinel.scoring.domain.ScoreResult;
import com.fraudsentinel.scoring.domain.Stage;
import com.fraudsentinel.scoring.domain.Transaction;
import com.fraudsentinel.scoring.domain.TransactionCompletedEvent;
import com.fraudsentinel.scoring.domain.TxnStatus;
import com.fraudsentinel.scoring.infra.KafkaPublishException;
import com.fraudsentinel.scoring.rule.FakeRule;
import com.fraudsentinel.scoring.rule.Rule;
import com.fraudsentinel.scoring.rule.RuleConfigEntity;
import com.fraudsentinel.scoring.rule.RuleFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.QueryTimeoutException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static com.fraudsentinel.scoring.rule.RuleFixtures.config;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ScoringServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");
    private static final Transaction TXN = new Transaction("T1", "ACC1", new BigDecimal("1000000"), "VND",
            "MOBILE", "ACC2", "DEV1", "1.1.1.1", NOW);

    /** Ngưỡng giống application.yaml: review 50, block 80. */
    private final FraudProperties props = new FraudProperties(new FraudProperties.DecisionThresholds(50, 80));
    private final List<Object> published = new ArrayList<>();

    private ScoringService service(List<Rule<?>> rules, List<RuleConfigEntity> configs) {
        return service(rules, configs, published::add);
    }

    private ScoringService service(List<Rule<?>> rules, List<RuleConfigEntity> configs,
                                   ApplicationEventPublisher publisher) {
        return new ScoringService(RuleFixtures.engine(rules, configs), props, publisher,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    // ---------- score(): đường INLINE ----------

    @ParameterizedTest
    @CsvSource({"0, APPROVE", "49, APPROVE", "50, REVIEW", "79, REVIEW", "80, BLOCK", "100, BLOCK"})
    void decision_follows_the_thresholds(int score, Decision expected) {
        ScoringService service = service(List.of(FakeRule.hitting("A")), List.of(config("A", score)));

        ScoreResult result = service.score(TXN);

        assertThat(result.score()).isEqualTo(score);
        assertThat(result.decision()).isEqualTo(expected);
    }

    @Test
    void total_score_is_capped_at_100_and_reasons_hold_only_rule_codes_in_rule_order() {
        ScoringService service = service(
                List.of(FakeRule.hitting("A"), FakeRule.passing("B"), FakeRule.hitting("C")),
                List.of(config("A", 60), config("B", 60), config("C", 60)));

        ScoreResult result = service.score(TXN);

        assertThat(result.score()).isEqualTo(100);
        assertThat(result.decision()).isEqualTo(Decision.BLOCK);
        assertThat(result.reasons()).containsExactly("A", "C");
        assertThat(result.txnId()).isEqualTo("T1");
    }

    @Test
    void approve_publishes_no_alert() {
        ScoringService service = service(List.of(FakeRule.passing("A")), List.of(config("A", 60)));

        ScoreResult result = service.score(TXN);

        assertThat(result.decision()).isEqualTo(Decision.APPROVE);
        assertThat(result.reasons()).isEmpty();
        assertThat(published).isEmpty();
    }

    @Test
    void review_publishes_one_inline_alert_with_funds_movement_unknown() {
        ScoringService service = service(List.of(FakeRule.hitting("A")), List.of(config("A", 60)));

        ScoreResult result = service.score(TXN);

        assertThat(published).singleElement().isInstanceOfSatisfying(RuleAlertEvent.class, e -> {
            assertThat(e.transaction()).isEqualTo(TXN);
            assertThat(e.result()).isEqualTo(result);
            assertThat(e.stage()).isEqualTo(Stage.INLINE);
            assertThat(e.fundsMoved()).isNull();   // core chưa thực hiện giao dịch
            assertThat(e.createdAt()).isEqualTo(NOW);
        });
    }

    // Invariant 4: một rule lỗi (vd. Redis timeout) chỉ bị bỏ qua, các rule khác vẫn được tính
    @Test
    void a_failing_rule_is_skipped_and_the_other_rules_still_count() {
        FakeRule broken = FakeRule.failing("BROKEN", new QueryTimeoutException("Redis command timed out"));
        FakeRule after = FakeRule.hitting("AFTER");
        ScoringService service = service(List.of(broken, after),
                List.of(config("BROKEN", 100), config("AFTER", 60)));

        ScoreResult result = service.score(TXN);

        assertThat(broken.calls()).isEqualTo(1);
        assertThat(result.decision()).isEqualTo(Decision.REVIEW);
        assertThat(result.reasons()).containsExactly("AFTER");
    }

    @Test
    void disabled_rule_and_rule_without_config_do_not_run() {
        FakeRule disabled = FakeRule.hitting("DISABLED");
        FakeRule unconfigured = FakeRule.hitting("NO_CONFIG");
        ScoringService service = service(List.of(disabled, unconfigured),
                List.of(config("DISABLED", false, 100, RuleFixtures.VALID_PARAMS, 0)));

        ScoreResult result = service.score(TXN);

        assertThat(disabled.calls()).isZero();
        assertThat(unconfigured.calls()).isZero();
        assertThat(result.decision()).isEqualTo(Decision.APPROVE);
    }

    // Invariant 3: publish lỗi phải lan ra ngoài để API trả 503, không được nuốt
    @Test
    void alert_publish_failure_propagates_so_the_api_can_answer_503() {
        ScoringService service = service(List.of(FakeRule.hitting("A")), List.of(config("A", 80)),
                event -> {
                    throw new KafkaPublishException("broker down", new RuntimeException());
                });

        assertThatThrownBy(() -> service.score(TXN)).isInstanceOf(KafkaPublishException.class);
    }

    // ---------- monitor(): đường MONITORING ----------

    // Invariant 2: chưa được chấm inline → chạy bù cả rule INLINE
    @Test
    void unscored_transaction_is_caught_up_with_inline_rules() {
        FakeRule inline = FakeRule.hitting("INL");
        FakeRule monitoring = FakeRule.monitoring("MON", (txn, p) -> false);
        ScoringService service = service(List.of(inline, monitoring),
                List.of(config("INL", 60), config("MON", 60)));

        service.monitor(new TransactionCompletedEvent(TXN, null, TxnStatus.EXECUTED));

        assertThat(inline.calls()).isEqualTo(1);
        assertThat(monitoring.calls()).isEqualTo(1);
        assertThat(published).singleElement().isInstanceOfSatisfying(RuleAlertEvent.class, e -> {
            assertThat(e.stage()).isEqualTo(Stage.MONITORING);
            assertThat(e.fundsMoved()).isTrue();
            assertThat(e.result().reasons()).containsExactly("INL");
        });
    }

    @Test
    void transaction_already_scored_inline_runs_only_monitoring_rules() {
        FakeRule inline = FakeRule.hitting("INL");
        FakeRule monitoring = FakeRule.monitoring("MON", (txn, p) -> true);
        ScoringService service = service(List.of(inline, monitoring),
                List.of(config("INL", 60), config("MON", 60)));

        service.monitor(new TransactionCompletedEvent(TXN, Decision.APPROVE, TxnStatus.EXECUTED));

        assertThat(inline.calls()).isZero();
        assertThat(published).singleElement().isInstanceOfSatisfying(RuleAlertEvent.class,
                e -> assertThat(e.result().reasons()).containsExactly("MON"));
    }

    @Test
    void declined_transaction_is_flagged_as_funds_not_moved() {
        ScoringService service = service(List.of(FakeRule.hitting("INL")), List.of(config("INL", 80)));

        service.monitor(new TransactionCompletedEvent(TXN, null, TxnStatus.DECLINED));

        assertThat(published).singleElement().isInstanceOfSatisfying(RuleAlertEvent.class,
                e -> assertThat(e.fundsMoved()).isFalse());
    }

    @Test
    void monitoring_approve_publishes_nothing() {
        ScoringService service = service(List.of(FakeRule.passing("INL")), List.of(config("INL", 80)));

        service.monitor(new TransactionCompletedEvent(TXN, null, TxnStatus.EXECUTED));

        assertThat(published).isEmpty();
    }
}
