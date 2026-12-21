package com.fraudsentinel.scoring.feature;

import java.time.Instant;

/** Các tài khoản đã dùng mỗi thiết bị, kể cả trong giao dịch bị từ chối. */
public interface DeviceAccounts {

    /** Số tài khoản khác nhau dùng thiết bị trong cửa sổ tính đến {@code at}, luôn tính cả {@code accountId}. */
    long countIncluding(String deviceId, String accountId, Instant at);

    /** Ghi nhận một lần dùng. Gọi lại nhiều lần hoặc sai thứ tự vẫn an toàn. */
    void recordUse(String deviceId, String accountId, Instant at);
}
