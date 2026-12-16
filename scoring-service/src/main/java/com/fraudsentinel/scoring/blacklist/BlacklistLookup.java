package com.fraudsentinel.scoring.blacklist;

import java.util.List;
import java.util.Set;

/**
 * Tra nhanh trên đường chấm điểm inline. Chỉ đọc bản sao Redis, không đụng DB.
 * Đặt ở package gốc của module để module rule dùng được (rule → blacklist, một chiều).
 */
public interface BlacklistLookup {

    /** Trong các key đưa vào, trả về những key đang bị chặn. Tất cả tra trong MỘT round-trip. */
    Set<BlacklistKey> findBlacklisted(List<BlacklistKey> keys);
}
