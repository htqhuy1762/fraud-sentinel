package com.fraudsentinel.scoring.feature;

import com.fraudsentinel.scoring.domain.Transaction;
import com.fraudsentinel.scoring.domain.TransactionCompletedEvent;
import com.fraudsentinel.scoring.domain.TxnStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * Cập nhật feature từ giao dịch ĐÃ HOÀN TẤT. Rule chỉ đọc feature, không tự ghi.
 */
@Component
public class FeatureUpdater {

    private static final Logger log = LoggerFactory.getLogger(FeatureUpdater.class);

    private final DeviceHistory devices;
    private final DeviceAccounts deviceAccounts;

    public FeatureUpdater(DeviceHistory devices, DeviceAccounts deviceAccounts) {
        this.devices = devices;
        this.deviceAccounts = deviceAccounts;
    }

    public void onCompleted(TransactionCompletedEvent event) {
        Transaction txn = event.transaction();
        if (txn.deviceId() == null || txn.deviceId().isBlank()) {
            return;
        }
        // Chỉ EXECUTED: ghi cả giao dịch bị từ chối sẽ cho kẻ gian "làm quen" thiết bị bằng cách thử lại
        if (event.status() == TxnStatus.EXECUTED) {
            update("known device", txn,
                    () -> devices.recordUse(txn.accountId(), txn.deviceId(), txn.timestamp()));
        }
        // Cả DECLINED: một máy thử nhiều tài khoản bị chặn vẫn là dấu hiệu xấu
        update("device accounts", txn,
                () -> deviceAccounts.recordUse(txn.deviceId(), txn.accountId(), txn.timestamp()));
    }

    /** Best-effort, từng feature riêng: một feature lỗi không làm mất feature còn lại, cũng không chặn partition. */
    private void update(String feature, Transaction txn, Runnable write) {
        try {
            write.run();
        } catch (DataAccessException e) {
            log.warn("Feature update skipped ({}) for txn {}: {}: {}", feature, txn.txnId(),
                    e.getClass().getSimpleName(), e.getMostSpecificCause().getMessage());
        }
    }
}
