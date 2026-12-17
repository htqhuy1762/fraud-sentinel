package com.fraudsentinel.scoring.blacklist;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface BlacklistRepository extends JpaRepository<BlacklistEntry, Long> {

    /**
     * Thêm mục mới nếu (type, value) chưa có mục chưa gỡ. Hai transaction cùng thêm một lúc:
     * bên sau chờ bên trước commit rồi DO NOTHING, không ném lỗi vi phạm uq_blacklist_active.
     * @return id mục vừa thêm, rỗng nếu đã có mục đang chặn
     */
    @Query(value = """
            INSERT INTO blacklist_entry
                (type, value, reason, source, source_ref, created_by, created_at, expires_at)
            VALUES
                (:type, :value, :reason, :source, :sourceRef, :createdBy, :createdAt, :expiresAt)
            ON CONFLICT (type, value) WHERE removed_at IS NULL DO NOTHING
            RETURNING id
            """, nativeQuery = true)
    Optional<Long> insertIfAbsent(@Param("type") String type,
                                  @Param("value") String value,
                                  @Param("reason") String reason,
                                  @Param("source") String source,
                                  @Param("sourceRef") String sourceRef,
                                  @Param("createdBy") String createdBy,
                                  @Param("createdAt") Instant createdAt,
                                  @Param("expiresAt") Instant expiresAt);

    /** Tối đa một dòng nhờ partial unique index uq_blacklist_active. Có thể đã hết hạn nhưng chưa gỡ. */
    Optional<BlacklistEntry> findByTypeAndValueAndRemovedAtIsNull(BlacklistType type, String value);

    /** Mọi mục chưa gỡ (kể cả đã hết hạn): dùng cho reconcile. */
    List<BlacklistEntry> findByRemovedAtIsNull();

    List<BlacklistEntry> findTop100ByRemovedAtIsNullOrderByCreatedAtDesc();
}
