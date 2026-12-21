package com.fraudsentinel.scoring.rule.impl;

import com.fraudsentinel.scoring.domain.Transaction;
import com.fraudsentinel.scoring.feature.DeviceAccounts;
import com.fraudsentinel.scoring.rule.RuleResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SharedDeviceRuleTest {

    private static final SharedDeviceRule.Params FIVE = new SharedDeviceRule.Params(5);
    private static final Instant AT = Instant.parse("2026-12-16T03:00:00Z");

    private final List<String> lookups = new ArrayList<>();

    private SharedDeviceRule rule(long accounts) {
        DeviceAccounts fake = new DeviceAccounts() {
            @Override
            public long countIncluding(String deviceId, String accountId, Instant at) {
                lookups.add(deviceId + "|" + accountId + "|" + at);
                return accounts;
            }

            @Override
            public void recordUse(String deviceId, String accountId, Instant at) {
                throw new AssertionError("rule chỉ được đọc DeviceAccounts, không được ghi");
            }
        };
        return new SharedDeviceRule(fake);
    }

    private static Transaction txn(String device) {
        return new Transaction("T1", "ACC1", new BigDecimal("100000"), "VND",
                "MOBILE", "RCV1", device, "1.1.1.1", AT);
    }

    @ParameterizedTest
    @ValueSource(longs = {5, 6, 100})
    void hits_from_min_accounts_with_score_from_config(long accounts) {
        RuleResult r = rule(accounts).evaluate(txn("DEV1"), FIVE, 50);

        assertThat(r.hit()).isTrue();
        assertThat(r.code()).isEqualTo("DEV_SHARED");
        assertThat(r.score()).isEqualTo(50);
        assertThat(r.reason()).isEqualTo("Device DEV1 used by " + accounts + " accounts");
        // Hai tham số đầu đều là String: truyền ngược thì compiler không báo
        assertThat(lookups).containsExactly("DEV1|ACC1|" + AT);
    }

    @ParameterizedTest
    @ValueSource(longs = {1, 4})
    void passes_below_min_accounts(long accounts) {
        assertThat(rule(accounts).evaluate(txn("DEV1"), FIVE, 50).hit()).isFalse();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void missing_device_passes_without_looking_up(String device) {
        assertThat(rule(100).evaluate(txn(device), FIVE, 50).hit()).isFalse();
        assertThat(lookups).isEmpty();
    }

    // Đếm luôn tính cả tài khoản hiện tại, nên ngưỡng 1 sẽ hit ở mọi giao dịch
    @ParameterizedTest
    @ValueSource(ints = {1, 0, -1})
    void rejects_min_accounts_below_two(int minAccounts) {
        assertThatThrownBy(() -> new SharedDeviceRule.Params(minAccounts))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void accepts_two_as_the_smallest_threshold() {
        assertThat(rule(2).evaluate(txn("DEV1"), new SharedDeviceRule.Params(2), 50).hit()).isTrue();
    }
}
