package com.fraudsentinel.scoring.blacklist;

public enum BlacklistSource {
    /** Analyst thêm tay qua API. */
    MANUAL,
    /** Tự động thêm khi một alert được kết luận CONFIRMED_FRAUD; source_ref = id của alert. */
    CONFIRMED_CASE
}
