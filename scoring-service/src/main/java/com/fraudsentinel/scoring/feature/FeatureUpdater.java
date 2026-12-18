package com.fraudsentinel.scoring.feature;

import com.fraudsentinel.scoring.domain.Transaction;
import com.fraudsentinel.scoring.domain.TransactionCompletedEvent;
import com.fraudsentinel.scoring.domain.TxnStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * Cập nhật feature từ giao dịch ĐÃ HOÀN TẤT. Rule chỉ đọc feature, không tự ghi,
 * để giao dịch bị chặn không làm thay đổi những gì rule coi là "bình thường".
 */
@Component
public class FeatureUpdater {

    private static final Logger log = LoggerFactory.getLogger(FeatureUpdater.class);

    private final DeviceHistory devices;

    public FeatureUpdater(DeviceHistory devices) {
        this.devices = devices;
    }

    public void onCompleted(TransactionCompletedEvent event) {
        if (event.status() != TxnStatus.EXECUTED) {
            return;   // bị từ chối thì không thành "quen": thử lại sau khi bị chặn vẫn bị coi là thiết bị mới
        }
        Transaction txn = event.transaction();
        if (txn.deviceId() == null || txn.deviceId().isBlank()) {
            return;
        }
        try {
            devices.recordUse(txn.accountId(), txn.deviceId(), txn.timestamp());
        } catch (DataAccessException e) {
            // best-effort: mất một lần ghi chỉ làm thiết bị bị coi là mới (REVIEW thừa), không lọt gian lận
            log.warn("Feature update skipped for txn {}: {}: {}", txn.txnId(),
                e.getClass().getSimpleName(), e.getMostSpecificCause().getMessage());
        }
    }
}
