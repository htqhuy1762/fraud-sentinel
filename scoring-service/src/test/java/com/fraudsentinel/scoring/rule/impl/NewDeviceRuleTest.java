package com.fraudsentinel.scoring.rule.impl;

import com.fraudsentinel.scoring.domain.Transaction;
import com.fraudsentinel.scoring.feature.DeviceHistory;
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

class NewDeviceRuleTest {

    private static final NewDeviceRule.Params TEN_MILLION = new NewDeviceRule.Params(new BigDecimal("10000000"));
    private static final Instant AT = Instant.parse("2026-12-16T03:00:00Z");

    /** Ghi lại mọi lần rule hỏi DeviceHistory, để kiểm "không gọi Redis khi không cần". */
    private final List<String> lookups = new ArrayList<>();

    private NewDeviceRule rule(boolean known) {
        DeviceHistory fake = new DeviceHistory() {
            @Override
            public boolean isKnown(String accountId, String deviceId, Instant at) {
                lookups.add(accountId + "|" + deviceId + "|" + at);
                return known;
            }

            @Override
            public void recordUse(String accountId, String deviceId, Instant at) {
                throw new AssertionError("rule chỉ được đọc DeviceHistory, không được ghi");
            }
        };
        return new NewDeviceRule(fake);
    }

    private static Transaction txn(String amount, String device) {
        return new Transaction("T1", "ACC1", new BigDecimal(amount), "VND",
                "MOBILE", "RCV1", device, "1.1.1.1", AT);
    }

    @Test
    void new_device_above_min_amount_hits_with_score_from_config() {
        RuleResult r = rule(false).evaluate(txn("10000001", "DEV1"), TEN_MILLION, 50);

        assertThat(r.hit()).isTrue();
        assertThat(r.code()).isEqualTo("DEV_NEW_AMT");
        assertThat(r.score()).isEqualTo(50);
        assertThat(r.reason()).isEqualTo("New device DEV1 with amount 10000001 above 10000000");
        assertThat(lookups).containsExactly("ACC1|DEV1|" + AT);   // tra theo thời điểm giao dịch, không theo giờ máy
    }

    @Test
    void known_device_passes() {
        RuleResult r = rule(true).evaluate(txn("50000000", "DEV1"), TEN_MILLION, 50);

        assertThat(r.hit()).isFalse();
        assertThat(lookups).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"10000000", "9999999.99", "1"})
    void amount_not_above_min_passes_without_looking_up_the_device(String amount) {
        RuleResult r = rule(false).evaluate(txn(amount, "DEV1"), TEN_MILLION, 50);

        assertThat(r.hit()).isFalse();
        assertThat(lookups).isEmpty();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void missing_device_passes_without_looking_up(String device) {
        RuleResult r = rule(false).evaluate(txn("50000000", device), TEN_MILLION, 50);

        assertThat(r.hit()).isFalse();
        assertThat(lookups).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1"})
    void rejects_non_positive_min_amount(String minAmount) {
        assertThatThrownBy(() -> new NewDeviceRule.Params(new BigDecimal(minAmount)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejects_missing_min_amount() {
        assertThatThrownBy(() -> new NewDeviceRule.Params(null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
