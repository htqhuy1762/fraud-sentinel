package com.fraudsentinel.scoring.rule;

import com.fraudsentinel.scoring.domain.Stage;
import com.fraudsentinel.scoring.domain.Transaction;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/** Rule giả: hành vi truyền vào bằng lambda, đếm số lần được gọi để kiểm rule có chạy hay không. */
public final class FakeRule implements Rule<FakeRule.Params> {

    /** Giống rule thật: kiểm tra giá trị trong compact constructor, Jackson bọc lỗi thành JacksonException. */
    public record Params(int limit) {
        public Params {
            if (limit < 0) {
                throw new IllegalArgumentException("limit must be >= 0");
            }
        }
    }

    @FunctionalInterface
    public interface Behavior {
        boolean hits(Transaction txn, Params params);
    }

    private final String code;
    private final Set<Stage> stages;
    private final Behavior behavior;
    private final AtomicInteger calls = new AtomicInteger();

    private FakeRule(String code, Set<Stage> stages, Behavior behavior) {
        this.code = code;
        this.stages = stages;
        this.behavior = behavior;
    }

    public static FakeRule inline(String code, Behavior behavior) {
        return new FakeRule(code, Set.of(Stage.INLINE), behavior);
    }

    public static FakeRule monitoring(String code, Behavior behavior) {
        return new FakeRule(code, Set.of(Stage.MONITORING), behavior);
    }

    public static FakeRule hitting(String code) {
        return inline(code, (txn, p) -> true);
    }

    public static FakeRule passing(String code) {
        return inline(code, (txn, p) -> false);
    }

    public static FakeRule failing(String code, RuntimeException error) {
        return inline(code, (txn, p) -> {
            throw error;
        });
    }

    public int calls() {
        return calls.get();
    }

    @Override public String code() { return code; }
    @Override public SubjectType subjectType() { return SubjectType.CUSTOMER; }
    @Override public Class<Params> paramsType() { return Params.class; }
    @Override public Set<Stage> stages() { return stages; }

    @Override
    public RuleResult evaluate(Transaction txn, Params params, int score) {
        calls.incrementAndGet();
        return behavior.hits(txn, params) ? RuleResult.hit(code, score, "fake hit") : RuleResult.pass(code);
    }
}
