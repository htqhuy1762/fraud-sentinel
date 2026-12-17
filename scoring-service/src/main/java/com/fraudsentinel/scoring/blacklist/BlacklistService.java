package com.fraudsentinel.scoring.blacklist;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * DB là nguồn gốc; Redis (bl:{TYPE}:{value} → id) là bản sao để tra nhanh, ghi sau khi commit.
 */
@Service
public class BlacklistService {

    private static final Logger log = LoggerFactory.getLogger(BlacklistService.class);

    private static final RedisScript<Long> DELETE_IF_EQUALS =
            RedisScript.of(new ClassPathResource("scripts/delete-if-equals.lua"), Long.class);

    private final BlacklistRepository repository;
    private final StringRedisTemplate redis;
    private final Clock clock;

    public BlacklistService(BlacklistRepository repository, StringRedisTemplate redis, Clock clock) {
        this.repository = repository;
        this.redis = redis;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<BlacklistEntryView> listActive() {
        return repository.findTop100ByRemovedAtIsNullOrderByCreatedAtDesc()
            .stream().map(BlacklistEntryView::of).toList();
    }

    @Transactional
    public BlacklistEntryView addManual(BlacklistType type, String value, String reason,
                                        Integer ttlHours, String analyst) {
        Instant now = Instant.now(clock);
        activeEntry(type, value, analyst, now).ifPresent(old -> {
            throw new BlacklistStateException(
                type + " " + value + " is already blacklisted (entry " + old.getId() + ")");
        });
        Instant expiresAt = ttlHours == null ? null : now.plus(Duration.ofHours(ttlHours));
        Long id = insert(type, value, reason, BlacklistSource.MANUAL, null, analyst, now, expiresAt)
            .orElseThrow(() -> new BlacklistStateException(
                type + " " + value + " was blacklisted concurrently by another request"));
        return BlacklistEntryView.of(repository.findById(id).orElseThrow());
    }

    /**
     * Vòng phản hồi: case được xác nhận gian lận → chặn tài khoản NHẬN và THIẾT BỊ.
     * Không chặn tài khoản gửi (thường là nạn nhân), không chặn IP (NAT, nhiều người dùng chung).
     * Idempotent: đã bị chặn rồi thì bỏ qua, không báo lỗi.
     */
    @Transactional
    public void addFromConfirmedCase(Long alertId, String receiverAccount, String deviceId, String confirmedBy) {
        Instant now = Instant.now(clock);
        String reason = "Confirmed fraud case, alert " + alertId;
        String ref = String.valueOf(alertId);
        blockIfAbsent(BlacklistType.ACCOUNT, receiverAccount, reason, ref, confirmedBy, now);
        blockIfAbsent(BlacklistType.DEVICE, deviceId, reason, ref, confirmedBy, now);
    }

    private void blockIfAbsent(BlacklistType type, String value, String reason, String ref,
                               String actor, Instant now) {
        if (value == null || value.isBlank()) {
            return;   // giao dịch không có người nhận / thiết bị thì không có gì để chặn
        }
        boolean inserted = activeEntry(type, value, actor, now).isEmpty()
            && insert(type, value, reason, BlacklistSource.CONFIRMED_CASE, ref, actor, now, null).isPresent();
        if (!inserted) {
            log.info("{} {} already blacklisted, skipping (alert {})", type, value, ref);
        }
    }

    @Transactional
    public BlacklistEntryView remove(Long id, String analyst) {
        BlacklistEntry entry = repository.findById(id).orElseThrow(() -> new BlacklistNotFoundException(id));
        entry.remove(analyst, Instant.now(clock));

        String key = entry.redisKey();
        String entryId = String.valueOf(entry.getId());
        afterCommit("remove " + key, () -> deleteIfEquals(key, entryId));
        return BlacklistEntryView.of(entry);
    }

    /**
     * Chỉ xóa khi key còn trỏ tới đúng mục này. Nếu một mục mới cho cùng (type, value) đã kịp SET key
     * trước khi lệnh xóa này chạy, xóa thẳng tay sẽ làm mục mới mất khỏi Redis và kẻ gian lọt qua.
     */
    private boolean deleteIfEquals(String key, String expectedId) {
        Long deleted = redis.execute(DELETE_IF_EQUALS, List.of(key), expectedId);
        return deleted != null && deleted > 0;
    }

    /**
     * Chạy action SAU KHI transaction DB commit thành công. Rollback thì action không chạy.
     * Lỗi Redis ở đây chỉ log: DB đã commit rồi, reconcile() sẽ sửa Redis sau.
     */
    private static void afterCommit(String description, Runnable action) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    action.run();
                } catch (RuntimeException e) {
                    log.warn("Redis sync failed after commit ({}), reconcile will repair it", description, e);
                }
            }
        });
    }

    /**
     * Mục đang chặn (type, value). Mục chưa gỡ nhưng đã hết hạn thì gỡ luôn (kèm flush) và coi như không có.
     */
    private Optional<BlacklistEntry> activeEntry(BlacklistType type, String value, String actor, Instant now) {
        Optional<BlacklistEntry> existing = repository.findByTypeAndValueAndRemovedAtIsNull(type, value);
        if (existing.isPresent() && !existing.get().isActive(now)) {
            existing.get().remove(actor, now);
            repository.flush();   // UPDATE phải xuống DB trước INSERT mục mới (partial unique index)
            return Optional.empty();
        }
        return existing;
    }

    /**
     * Lưu mục mới; ghi key Redis sau khi commit, TTL tính từ expiresAt.
     * activeEntry() kiểm tra trước nhưng không chặn được hai request cùng qua bước kiểm tra,
     * nên chính câu INSERT phải chịu trùng (ON CONFLICT DO NOTHING).
     * @return id mục mới, rỗng nếu transaction khác vừa thêm cùng (type, value)
     */
    private Optional<Long> insert(BlacklistType type, String value, String reason, BlacklistSource source,
                                  String sourceRef, String actor, Instant now, Instant expiresAt) {
        Optional<Long> inserted = repository.insertIfAbsent(
            type.name(), value, reason, source.name(), sourceRef, actor, now, expiresAt);
        if (inserted.isEmpty()) {
            return inserted;
        }

        String key = BlacklistEntry.redisKey(type, value);
        String id = String.valueOf(inserted.get());
        afterCommit("add " + key, () -> {
            if (expiresAt == null) {
                redis.opsForValue().set(key, id);
            } else {
                redis.opsForValue().set(key, id, Duration.between(Instant.now(clock), expiresAt));
            }
        });
        return inserted;
    }

    /**
     * Đưa Redis về khớp DB: ghi lại mọi mục đang chặn, xóa key không còn mục tương ứng.
     * Chỉ ghi Redis, không sửa DB. Chạy lại bao nhiêu lần cũng cho cùng kết quả.
     */
    @EventListener(ApplicationReadyEvent.class)
    @Scheduled(fixedDelayString = "${app.blacklist.reconcile-ms}",
        initialDelayString = "${app.blacklist.reconcile-ms}")
    public void reconcile() {
        try {
            doReconcile();
        } catch (RuntimeException e) {
            log.warn("Blacklist reconcile failed, will retry on next run", e);
        }
    }

    private void doReconcile() {
        Instant now = Instant.now(clock);

        // 1. Ghi lại mọi mục đang chặn: sửa key bị thiếu và TTL bị sai
        Set<String> expected = new HashSet<>();
        for (BlacklistEntry entry : repository.findByRemovedAtIsNull()) {
            if (!entry.isActive(now)) {
                continue;   // đã hết hạn: không ghi lại; key cũ (nếu còn) sẽ bị xóa ở bước 2
            }
            String key = entry.redisKey();
            String id = String.valueOf(entry.getId());
            expected.add(key);
            if (entry.getExpiresAt() == null) {
                redis.opsForValue().set(key, id);
            } else {
                redis.opsForValue().set(key, id, Duration.between(now, entry.getExpiresAt()));
            }
        }

        // 2. Duyệt bl:* bằng SCAN (không dùng KEYS), gom các key không nằm trong expected
        List<String> candidates = new ArrayList<>();
        ScanOptions options = ScanOptions.scanOptions().match("bl:*").count(500).build();
        try (Cursor<String> cursor = redis.scan(options)) {
            while (cursor.hasNext()) {
                String key = cursor.next();
                if (!expected.contains(key)) {
                    candidates.add(key);
                }
            }
        }

        // 3. Hỏi lại DB trước khi xóa; chỉ xóa nếu key vẫn giữ đúng value đã kiểm tra
        int deleted = 0;
        for (String key : candidates) {
            String id = redis.opsForValue().get(key);
            if (id == null) {
                continue;   // key đã tự hết TTL trong lúc quét
            }
            if (isStale(key, id, now) && deleteIfEquals(key, id)) {
                deleted++;
            }
        }
        log.info("Blacklist reconcile: {} active entries written, {} stale keys deleted",
            expected.size(), deleted);
    }

    /**
     * Key lạc thật sự, hay là mục vừa được thêm SAU lúc đọc DB ở bước 1?
     * Value của key là id, nên tra lại DB theo id.
     */
    private boolean isStale(String key, String id, Instant now) {
        try {
            return repository.findById(Long.parseLong(id))
                .map(e -> e.getRemovedAt() != null || !e.isActive(now) || !e.redisKey().equals(key))
                .orElse(true);
        } catch (NumberFormatException e) {
            return true;    // value rác, không phải id
        }
    }
}
