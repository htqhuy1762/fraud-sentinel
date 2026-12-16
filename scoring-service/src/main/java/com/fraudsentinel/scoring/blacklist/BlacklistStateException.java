package com.fraudsentinel.scoring.blacklist;

import com.fraudsentinel.scoring.common.ConflictException;

public class BlacklistStateException extends ConflictException {
    public BlacklistStateException(String message) {
        super(message);
    }
}
