package com.fraudsentinel.scoring.rule.impl;

import com.fraudsentinel.scoring.domain.Transaction;
import com.fraudsentinel.scoring.feature.DeviceAccounts;
import com.fraudsentinel.scoring.rule.*;
import org.springframework.stereotype.Component;

@Component
public class SharedDeviceRule implements Rule<SharedDeviceRule.Params> {

    public record Params(int minAccounts) {
        public Params {
            if (minAccounts < 2) {
                throw new IllegalArgumentException("minAccounts must be >= 2");
            }
        }
    }

    private final DeviceAccounts deviceAccounts;

    public SharedDeviceRule(DeviceAccounts deviceAccounts) {
        this.deviceAccounts = deviceAccounts;
    }

    @Override public String code() { return "DEV_SHARED"; }
    @Override public SubjectType subjectType() { return SubjectType.CUSTOMER; }
    @Override public Class<Params> paramsType() { return Params.class; }

    @Override
    public RuleResult evaluate(Transaction txn, Params p, int score) {
        if (txn.deviceId() == null || txn.deviceId().isBlank()) {
            return RuleResult.pass(code());
        }
        long accounts = deviceAccounts.countIncluding(txn.deviceId(), txn.accountId(), txn.timestamp());
        if (accounts < p.minAccounts()) {
            return RuleResult.pass(code());
        }
        return RuleResult.hit(code(), score,
                "Device %s used by %d accounts".formatted(txn.deviceId(), accounts));
    }
}
