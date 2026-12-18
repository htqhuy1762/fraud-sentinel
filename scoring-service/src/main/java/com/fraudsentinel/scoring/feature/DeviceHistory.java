package com.fraudsentinel.scoring.feature;

import java.time.Instant;

/**
 * Thiết bị mà mỗi tài khoản đã dùng cho giao dịch ĐÃ THỰC HIỆN.
 * Rule chỉ đọc (isKnown); chỉ FeatureUpdater được ghi (recordUse), và chỉ khi core báo EXECUTED.
 */
public interface DeviceHistory {

    /** true nếu tài khoản đã dùng thiết bị này trong khoảng retention tính đến thời điểm {@code at}. */
    boolean isKnown(String accountId, String deviceId, Instant at);

    /** Ghi nhận một lần dùng; chỉ cập nhật khi {@code at} mới hơn lần đã lưu. Gọi lại nhiều lần vẫn an toàn. */
    void recordUse(String accountId, String deviceId, Instant at);
}
