-- Shared device: at least minAccounts different accounts used the same device
-- within app.features.device-accounts-days, counting the account being scored.
INSERT INTO rule_config (code, enabled, score, params, updated_by, updated_at) VALUES
    ('DEV_SHARED', true, 50, '{"minAccounts": 5}', 'migration', now());
