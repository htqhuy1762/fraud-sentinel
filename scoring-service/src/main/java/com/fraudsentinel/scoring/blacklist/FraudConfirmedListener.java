package com.fraudsentinel.scoring.blacklist;

import com.fraudsentinel.scoring.domain.FraudConfirmedEvent;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
class FraudConfirmedListener {

    private final BlacklistService service;

    FraudConfirmedListener(BlacklistService service) {
        this.service = service;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void on(FraudConfirmedEvent event) {
        service.addFromConfirmedCase(event.alertId(), event.receiverAccount(),
            event.deviceId(), event.confirmedBy());
    }
}
