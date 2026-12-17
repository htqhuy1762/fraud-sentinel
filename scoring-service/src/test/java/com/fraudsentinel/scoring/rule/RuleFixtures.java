package com.fraudsentinel.scoring.rule;

import com.fraudsentinel.scoring.Fakes;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;

/** Dựng RuleConfigProvider / RuleEngine thật trên một repository giả, không cần DB. */
public final class RuleFixtures {

    public static final String VALID_PARAMS = "{\"limit\": 0}";

    private RuleFixtures() {}

    public static RuleConfigEntity config(String code, int score) {
        return config(code, true, score, VALID_PARAMS, 0);
    }

    public static RuleConfigEntity config(String code, boolean enabled, int score, String params, long version) {
        RuleConfigEntity e = new RuleConfigEntity();
        e.update(enabled, score, params, "test", Instant.EPOCH);
        Fakes.setField(e, "code", code);
        Fakes.setField(e, "version", version);
        return e;
    }

    /** findAll() gọi lại supplier mỗi lần reload, để test đổi dữ liệu (hoặc ném lỗi) giữa các lần nạp. */
    public static RuleConfigProvider provider(List<Rule<?>> rules, Supplier<List<RuleConfigEntity>> configs) {
        RuleConfigRepository repository = Fakes.repository(RuleConfigRepository.class, (method, args) ->
                switch (method) {
                    case "findAll" -> configs.get();
                    default -> throw new UnsupportedOperationException(method);
                });
        return new RuleConfigProvider(repository, JsonMapper.builder().build(), rules);
    }

    public static RuleEngine engine(List<Rule<?>> rules, List<RuleConfigEntity> configs) {
        return new RuleEngine(rules, provider(rules, () -> configs));
    }
}
