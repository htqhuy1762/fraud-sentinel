package com.fraudsentinel.scoring.blacklist;

import java.time.Instant;

public record BlacklistEntryView(Long id, BlacklistType type, String value, String reason,
                                 BlacklistSource source, String sourceRef,
                                 String createdBy, Instant createdAt, Instant expiresAt,
                                 String removedBy, Instant removedAt) {

    static BlacklistEntryView of(BlacklistEntry e) {
        return new BlacklistEntryView(e.getId(), e.getType(), e.getValue(), e.getReason(),
                e.getSource(), e.getSourceRef(),
                e.getCreatedBy(), e.getCreatedAt(), e.getExpiresAt(),
                e.getRemovedBy(), e.getRemovedAt());
    }
}
