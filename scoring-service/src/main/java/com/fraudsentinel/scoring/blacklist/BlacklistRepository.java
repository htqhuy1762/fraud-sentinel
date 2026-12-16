package com.fraudsentinel.scoring.blacklist;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface BlacklistRepository extends JpaRepository<BlacklistEntry, Long> {

    /** Tối đa một dòng nhờ partial unique index uq_blacklist_active. Có thể đã hết hạn nhưng chưa gỡ. */
    Optional<BlacklistEntry> findByTypeAndValueAndRemovedAtIsNull(BlacklistType type, String value);

    /** Mọi mục chưa gỡ (kể cả đã hết hạn): dùng cho reconcile. */
    List<BlacklistEntry> findByRemovedAtIsNull();

    List<BlacklistEntry> findTop100ByRemovedAtIsNullOrderByCreatedAtDesc();
}
