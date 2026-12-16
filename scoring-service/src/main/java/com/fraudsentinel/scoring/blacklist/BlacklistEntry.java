package com.fraudsentinel.scoring.blacklist;

import jakarta.persistence.*;

import java.time.Instant;

/**
 * Một mục blacklist. DB là nguồn gốc, Redis chỉ là bản sao để tra nhanh.
 * Gỡ = đánh dấu removed_at (soft remove), không xóa dòng, để giữ lịch sử.
 */
@Entity
@Table(name = "blacklist_entry")
public class BlacklistEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    private BlacklistType type;

    private String value;
    private String reason;

    @Enumerated(EnumType.STRING)
    private BlacklistSource source;

    private String sourceRef;
    private String createdBy;
    private Instant createdAt;
    private Instant expiresAt;
    private String removedBy;
    private Instant removedAt;

    protected BlacklistEntry() {}

    /** @param expiresAt null = vĩnh viễn */
    static BlacklistEntry create(BlacklistType type, String value, String reason,
                                 BlacklistSource source, String sourceRef,
                                 String createdBy, Instant createdAt, Instant expiresAt) {
        BlacklistEntry e = new BlacklistEntry();
        e.type = type;
        e.value = value;
        e.reason = reason;
        e.source = source;
        e.sourceRef = sourceRef;
        e.createdBy = createdBy;
        e.createdAt = createdAt;
        e.expiresAt = expiresAt;
        return e;
    }

    /** Còn hiệu lực: chưa bị gỡ và chưa hết hạn tại thời điểm now. */
    boolean isActive(Instant now) {
        return removedAt == null && (expiresAt == null || expiresAt.isAfter(now));
    }

    void remove(String actor, Instant now) {
        if (removedAt != null) {
            throw new BlacklistStateException("Blacklist entry " + id + " was already removed at " + removedAt);
        }
        this.removedBy = actor;
        this.removedAt = now;
    }

    /** Key Redis của mục này. */
    String redisKey() {
        return redisKey(type, value);
    }

    static String redisKey(BlacklistType type, String value) {
        return "bl:" + type.name() + ":" + value;
    }

    public Long getId() { return id; }
    public BlacklistType getType() { return type; }
    public String getValue() { return value; }
    public String getReason() { return reason; }
    public BlacklistSource getSource() { return source; }
    public String getSourceRef() { return sourceRef; }
    public String getCreatedBy() { return createdBy; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public String getRemovedBy() { return removedBy; }
    public Instant getRemovedAt() { return removedAt; }
}
