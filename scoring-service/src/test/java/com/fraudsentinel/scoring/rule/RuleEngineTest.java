package com.fraudsentinel.scoring.rule;

import com.fraudsentinel.scoring.domain.Stage;
import com.fraudsentinel.scoring.domain.Transaction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.QueryTimeoutException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static com.fraudsentinel.scoring.rule.RuleFixtures.config;
import static org.assertj.core.api.Assertions.assertThat;

/** Cả hai loại lỗi đều fail-open (đã có ở ScoringServiceTest); ở đây chỉ kiểm cách ghi log. */
@ExtendWith(OutputCaptureExtension.class)
class RuleEngineTest {

    private static final Transaction TXN = new Transaction("T1", "ACC1", new BigDecimal("1000000"), "VND",
            "MOBILE", "ACC2", "DEV1", "1.1.1.1", Instant.parse("2026-12-17T03:00:00Z"));

    // Redis sập thì lỗi này lặp lại ở mọi giao dịch: một dòng WARN, không stack trace
    @Test
    void infrastructure_failure_is_one_warn_line_without_stack_trace(CapturedOutput output) {
        QueryTimeoutException timeout = new QueryTimeoutException("Redis command timed out",
                new RuntimeException("Command timed out after 200 millisecond(s)"));
        RuleEngine engine = RuleFixtures.engine(List.of(FakeRule.failing("REDIS_RULE", timeout)),
                List.of(config("REDIS_RULE", 50)));

        List<RuleResult> hits = engine.evaluate(TXN, Set.of(Stage.INLINE));

        assertThat(hits).isEmpty();
        assertThat(output.getAll())
                .contains("WARN")
                .contains("Rule REDIS_RULE skipped for txn T1: QueryTimeoutException: "
                        + "Command timed out after 200 millisecond(s)")
                .doesNotContain("\tat ");
    }

    // Bug trong rule: vẫn bỏ qua rule, nhưng phải giữ stack trace để còn sửa
    @Test
    void bug_in_a_rule_is_logged_as_error_with_stack_trace(CapturedOutput output) {
        RuleEngine engine = RuleFixtures.engine(
                List.of(FakeRule.failing("BUGGY", new IllegalStateException("boom"))),
                List.of(config("BUGGY", 50)));

        engine.evaluate(TXN, Set.of(Stage.INLINE));

        assertThat(output.getAll())
                .contains("ERROR")
                .contains("Rule BUGGY failed for txn T1")
                .contains("java.lang.IllegalStateException: boom")
                .contains("\tat ");
    }
}
