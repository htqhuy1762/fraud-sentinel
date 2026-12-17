package com.fraudsentinel.scoring.rule;

import com.fraudsentinel.scoring.common.InvalidInputException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static com.fraudsentinel.scoring.rule.RuleFixtures.config;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RuleConfigProviderTest {

    private final List<Rule<?>> rules = List.of(FakeRule.passing("A"), FakeRule.passing("B"));

    /** Nội dung bảng rule_config; test đổi nó giữa các lần reload. */
    private final AtomicReference<Supplier<List<RuleConfigEntity>>> table = new AtomicReference<>();

    private RuleConfigProvider providerWith(RuleConfigEntity... rows) {
        tableHas(rows);
        return RuleFixtures.provider(rules, () -> table.get().get());
    }

    private void tableHas(RuleConfigEntity... rows) {
        List<RuleConfigEntity> list = List.of(rows);
        table.set(() -> list);
    }

    private void tableFails() {
        table.set(() -> {
            throw new DataAccessResourceFailureException("DB down");
        });
    }

    // ---------- nạp config ----------

    @Test
    void loads_typed_params_score_and_version() {
        RuleConfigProvider provider = providerWith(config("A", true, 40, "{\"limit\": 3}", 2));

        assertThat(provider.get("A"))
                .isEqualTo(new RuleConfig("A", true, 40, new FakeRule.Params(3), 2));
    }

    @Test
    void config_of_unknown_rule_is_ignored_and_rule_without_config_gets_none() {
        RuleConfigProvider provider = providerWith(config("A", 40), config("GHOST", 40));

        assertThat(provider.get("A")).isNotNull();
        assertThat(provider.get("B")).isNull();
        assertThat(provider.get("GHOST")).isNull();
    }

    @Test
    void reload_picks_up_changed_score_and_enabled_flag() {
        RuleConfigProvider provider = providerWith(config("A", true, 40, RuleFixtures.VALID_PARAMS, 0));

        tableHas(config("A", false, 70, "{\"limit\": 9}", 1));
        provider.refresh();

        assertThat(provider.get("A")).isEqualTo(new RuleConfig("A", false, 70, new FakeRule.Params(9), 1));
    }

    // Params sai của MỘT rule chỉ làm rule đó giữ config cũ; rule khác vẫn nhận config mới.
    // "null" là lỗi đã sửa: Jackson đọc literal null thành params null mà không ném lỗi.
    @ParameterizedTest
    @ValueSource(strings = {"{\"limit\": -1}", "{oops", "[]", "null"})
    void invalid_params_on_refresh_keep_the_previous_config_of_that_rule_only(String badParams) {
        RuleConfigProvider provider = providerWith(config("A", 40), config("B", 40));
        RuleConfig previousA = provider.get("A");

        tableHas(config("A", true, 90, badParams, 1), config("B", true, 90, RuleFixtures.VALID_PARAMS, 1));
        provider.refresh();

        assertThat(provider.get("A")).isEqualTo(previousA);
        assertThat(provider.get("B").score()).isEqualTo(90);
    }

    // Hành vi hiện tại (chưa chốt có nên fail-fast không): lúc khởi động không có bản cũ để giữ → rule không chạy
    @Test
    void invalid_params_at_startup_leave_the_rule_without_config() {
        RuleConfigProvider provider = providerWith(config("A", true, 40, "null", 0), config("B", 40));

        assertThat(provider.get("A")).isNull();
        assertThat(provider.get("B")).isNotNull();
    }

    @Test
    void repository_failure_on_refresh_keeps_the_whole_snapshot() {
        RuleConfigProvider provider = providerWith(config("A", 40), config("B", 50));
        RuleConfig a = provider.get("A");
        RuleConfig b = provider.get("B");

        tableFails();

        assertThatCode(provider::refresh).doesNotThrowAnyException();
        assertThat(provider.get("A")).isEqualTo(a);
        assertThat(provider.get("B")).isEqualTo(b);
    }

    @Test
    void repository_failure_at_startup_fails_fast() {
        tableFails();

        assertThatThrownBy(() -> RuleFixtures.provider(rules, () -> table.get().get()))
                .isInstanceOf(DataAccessResourceFailureException.class);
    }

    // ---------- validateParams(): kiểm tra trước khi lưu qua PUT /rules/{code} ----------

    @Test
    void validate_accepts_valid_params() {
        RuleConfigProvider provider = providerWith(config("A", 40));

        assertThatCode(() -> provider.validateParams("A", "{\"limit\": 5}")).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"limit\": -1}", "{oops", "[]", "null"})
    void validate_rejects_invalid_params_as_bad_input(String badParams) {
        RuleConfigProvider provider = providerWith(config("A", 40));

        assertThatThrownBy(() -> provider.validateParams("A", badParams))
                .isInstanceOf(InvalidInputException.class)
                .hasMessageContaining("A");
    }

    @Test
    void validate_rejects_unknown_rule() {
        RuleConfigProvider provider = providerWith(config("A", 40));

        assertThatThrownBy(() -> provider.validateParams("GHOST", "{}"))
                .isInstanceOf(RuleNotFoundException.class);
    }
}
