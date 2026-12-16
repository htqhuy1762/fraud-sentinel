package com.fraudsentinel.scoring.rule.impl;

import com.fraudsentinel.scoring.blacklist.BlacklistKey;
import com.fraudsentinel.scoring.blacklist.BlacklistLookup;
import com.fraudsentinel.scoring.blacklist.BlacklistType;
import com.fraudsentinel.scoring.domain.Transaction;
import com.fraudsentinel.scoring.rule.RuleResult;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BlacklistRuleTest {

    private static final BlacklistRule.Params ALL = new BlacklistRule.Params(true, true, true);

    /** Mỗi lần rule gọi lookup thì ghi lại danh sách key, để kiểm "một round-trip". */
    private final List<List<BlacklistKey>> calls = new ArrayList<>();

    private BlacklistRule ruleBlocking(BlacklistKey... blocked) {
        Set<BlacklistKey> blockedSet = Set.of(blocked);
        BlacklistLookup fake = keys -> {
            calls.add(keys);
            return keys.stream().filter(blockedSet::contains)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
        };
        return new BlacklistRule(fake);
    }

    private static Transaction txn(String sender, String receiver, String device, String ip) {
        return new Transaction("T1", sender, new BigDecimal("1000000"), "VND",
                "MOBILE", receiver, device, ip, Instant.parse("2026-12-16T03:00:00Z"));
    }

    private static BlacklistKey account(String v) { return new BlacklistKey(BlacklistType.ACCOUNT, v); }
    private static BlacklistKey device(String v)  { return new BlacklistKey(BlacklistType.DEVICE, v); }
    private static BlacklistKey ip(String v)      { return new BlacklistKey(BlacklistType.IP, v); }

    @Test
    void passes_when_nothing_is_blacklisted_and_looks_up_all_four_keys_in_one_call() {
        RuleResult r = ruleBlocking().evaluate(txn("S", "R", "D", "1.1.1.1"), ALL, 100);

        assertThat(r.hit()).isFalse();
        assertThat(calls).hasSize(1);
        assertThat(calls.get(0)).containsExactly(account("S"), account("R"), device("D"), ip("1.1.1.1"));
    }

    @Test
    void hits_on_blacklisted_receiver_with_score_from_config_and_role_in_reason() {
        RuleResult r = ruleBlocking(account("MULE")).evaluate(txn("S", "MULE", "D", "1.1.1.1"), ALL, 77);

        assertThat(r.hit()).isTrue();
        assertThat(r.code()).isEqualTo("BLACKLIST");
        assertThat(r.score()).isEqualTo(77);   // lấy từ config, không hard-code
        assertThat(r.reason()).isEqualTo("Blacklisted: receiver account MULE");
    }

    @Test
    void lists_every_hit_in_reason() {
        RuleResult r = ruleBlocking(account("MULE"), device("D"))
                .evaluate(txn("S", "MULE", "D", "1.1.1.1"), ALL, 100);

        assertThat(r.reason()).isEqualTo("Blacklisted: receiver account MULE, device D");
    }

    @Test
    void does_not_look_up_groups_switched_off_in_params() {
        var onlyAccounts = new BlacklistRule.Params(true, false, false);
        RuleResult r = ruleBlocking(device("D"), ip("1.1.1.1"))
                .evaluate(txn("S", "R", "D", "1.1.1.1"), onlyAccounts, 100);

        assertThat(r.hit()).isFalse();
        assertThat(calls.get(0)).containsExactly(account("S"), account("R"));
    }

    @Test
    void skips_lookup_entirely_when_there_is_nothing_to_check() {
        var none = new BlacklistRule.Params(false, false, false);
        RuleResult r = ruleBlocking().evaluate(txn("S", "R", "D", "1.1.1.1"), none, 100);

        assertThat(r.hit()).isFalse();
        assertThat(calls).isEmpty();           // không tốn round-trip Redis nào
    }

    @Test
    void ignores_null_and_blank_fields() {
        ruleBlocking().evaluate(txn("S", null, " ", null), ALL, 100);

        assertThat(calls.get(0)).containsExactly(account("S"));
    }

    @Test
    void sender_equal_to_receiver_is_looked_up_once_and_labelled_as_sender() {
        RuleResult r = ruleBlocking(account("SAME")).evaluate(txn("SAME", "SAME", null, null), ALL, 100);

        assertThat(calls.get(0)).containsExactly(account("SAME"));
        assertThat(r.reason()).isEqualTo("Blacklisted: sender account SAME");
    }

    @Test
    void propagates_lookup_failure_so_rule_engine_can_fail_open() {
        BlacklistRule rule = new BlacklistRule(keys -> { throw new IllegalStateException("redis down"); });

        assertThatThrownBy(() -> rule.evaluate(txn("S", "R", "D", "1.1.1.1"), ALL, 100))
                .isInstanceOf(IllegalStateException.class);
    }
}
