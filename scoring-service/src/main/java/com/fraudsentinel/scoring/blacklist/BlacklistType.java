package com.fraudsentinel.scoring.blacklist;

/** Loại đối tượng bị chặn. Tên enum là một phần của key Redis: bl:{TYPE}:{value}. */
public enum BlacklistType {
    ACCOUNT,
    DEVICE,
    IP
}
