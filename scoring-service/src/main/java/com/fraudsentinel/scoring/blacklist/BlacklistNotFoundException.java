package com.fraudsentinel.scoring.blacklist;

import com.fraudsentinel.scoring.common.NotFoundException;

public class BlacklistNotFoundException extends NotFoundException {
    public BlacklistNotFoundException(Long id) {
        super("Blacklist entry " + id + " not found");
    }
}
