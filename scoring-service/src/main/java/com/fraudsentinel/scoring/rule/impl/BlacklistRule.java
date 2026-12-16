package com.fraudsentinel.scoring.rule.impl;

import com.fraudsentinel.scoring.blacklist.BlacklistKey;
import com.fraudsentinel.scoring.blacklist.BlacklistLookup;
import com.fraudsentinel.scoring.blacklist.BlacklistType;
import com.fraudsentinel.scoring.domain.Transaction;
import com.fraudsentinel.scoring.rule.*;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Component
public class BlacklistRule implements Rule<BlacklistRule.Params> {

    /** Bật/tắt từng nhóm qua rule_config, không cần deploy lại. */
    public record Params(boolean checkAccounts, boolean checkDevice, boolean checkIp) {}

    private final BlacklistLookup lookup;

    public BlacklistRule(BlacklistLookup lookup) {
        this.lookup = lookup;
    }

    @Override public String code() { return "BLACKLIST"; }
    @Override public SubjectType subjectType() { return SubjectType.CUSTOMER; }
    @Override public Class<Params> paramsType() { return Params.class; }

    @Override
    public RuleResult evaluate(Transaction txn, Params p, int score) {
        // key → nhãn để reason nói rõ vai trò (người gửi và người nhận cùng tra dưới loại ACCOUNT)
        Map<BlacklistKey, String> candidates = new LinkedHashMap<>();
        if (p.checkAccounts()) {
            add(candidates, BlacklistType.ACCOUNT, txn.accountId(), "sender account");
            add(candidates, BlacklistType.ACCOUNT, txn.receiverAccount(), "receiver account");
        }
        if (p.checkDevice()) {
            add(candidates, BlacklistType.DEVICE, txn.deviceId(), "device");
        }
        if (p.checkIp()) {
            add(candidates, BlacklistType.IP, txn.ip(), "ip");
        }
        if (candidates.isEmpty()) {
            return RuleResult.pass(code());
        }

        Set<BlacklistKey> hits = lookup.findBlacklisted(new ArrayList<>(candidates.keySet()));
        if (hits.isEmpty()) {
            return RuleResult.pass(code());
        }
        List<String> parts = hits.stream()
            .map(k -> candidates.get(k) + " " + k.value())
            .toList();
        return RuleResult.hit(code(), score, "Blacklisted: " + String.join(", ", parts));
    }

    private static void add(Map<BlacklistKey, String> candidates, BlacklistType type, String value, String label) {
        if (value != null && !value.isBlank()) {
            candidates.putIfAbsent(new BlacklistKey(type, value), label);
        }
    }
}
