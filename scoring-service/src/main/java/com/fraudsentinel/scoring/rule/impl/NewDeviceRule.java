package com.fraudsentinel.scoring.rule.impl;

import com.fraudsentinel.scoring.domain.Transaction;
import com.fraudsentinel.scoring.feature.DeviceHistory;
import com.fraudsentinel.scoring.rule.*;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

@Component
public class NewDeviceRule implements Rule<NewDeviceRule.Params> {

    public record Params(BigDecimal minAmount) {
        public Params {
            if (minAmount == null || minAmount.signum() <= 0) {
                throw new IllegalArgumentException("minAmount must be > 0");
            }
        }
    }

    private final DeviceHistory devices;

    public NewDeviceRule(DeviceHistory devices) {
        this.devices = devices;
    }

    @Override public String code() { return "DEV_NEW_AMT"; }
    @Override public SubjectType subjectType() { return SubjectType.CUSTOMER; }
    @Override public Class<Params> paramsType() { return Params.class; }

    @Override
    public RuleResult evaluate(Transaction txn, Params p, int score) {
        // điều kiện rẻ kiểm trước: không đủ tiền hoặc không có thiết bị thì khỏi gọi Redis
        if (txn.amount().compareTo(p.minAmount()) <= 0
            || txn.deviceId() == null || txn.deviceId().isBlank()) {
            return RuleResult.pass(code());
        }
        if (devices.isKnown(txn.accountId(), txn.deviceId(), txn.timestamp())) {
            return RuleResult.pass(code());
        }
        return RuleResult.hit(code(), score,
            "New device %s with amount %s above %s".formatted(txn.deviceId(), txn.amount(), p.minAmount()));
    }
}
