package com.fraudsentinel.scoring.blacklist;

/** Một giá trị cần tra blacklist, ví dụ (ACCOUNT, "ACC-889102"). */
public record BlacklistKey(BlacklistType type, String value) {}
