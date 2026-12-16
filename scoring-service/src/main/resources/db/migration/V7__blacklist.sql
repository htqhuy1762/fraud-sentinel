-- Alert cần biết người nhận / thiết bị / IP để analyst xem và để blacklist khi xác nhận gian lận
ALTER TABLE fraud_alert
    ADD COLUMN receiver_account VARCHAR(64),
    ADD COLUMN device_id        VARCHAR(64),
    ADD COLUMN ip               VARCHAR(45);

CREATE TABLE blacklist_entry (
                                 id          BIGSERIAL    PRIMARY KEY,
                                 type        VARCHAR(16)  NOT NULL,   -- ACCOUNT / DEVICE / IP
                                 value       VARCHAR(64)  NOT NULL,
                                 reason      VARCHAR(500) NOT NULL,
                                 source      VARCHAR(16)  NOT NULL,   -- MANUAL / CONFIRMED_CASE
                                 source_ref  VARCHAR(64),             -- ví dụ id của alert đã xác nhận
                                 created_by  VARCHAR(64)  NOT NULL,
                                 created_at  TIMESTAMPTZ  NOT NULL,
                                 expires_at  TIMESTAMPTZ,             -- NULL = vĩnh viễn
                                 removed_by  VARCHAR(64),
                                 removed_at  TIMESTAMPTZ              -- gỡ = đánh dấu, không xóa dòng (giữ lịch sử)
);

-- Mỗi (type, value) chỉ có tối đa MỘT mục chưa bị gỡ
CREATE UNIQUE INDEX uq_blacklist_active ON blacklist_entry (type, value) WHERE removed_at IS NULL;

INSERT INTO rule_config (code, enabled, score, params, updated_by, updated_at) VALUES
    ('BLACKLIST', true, 100, '{"checkAccounts": true, "checkDevice": true, "checkIp": true}', 'migration', now());
