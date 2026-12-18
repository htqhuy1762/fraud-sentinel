-- New device + high amount: a device never used by this account (or not used for longer
-- than app.features.known-device-days) combined with an amount above minAmount.
INSERT INTO rule_config (code, enabled, score, params, updated_by, updated_at) VALUES
    ('DEV_NEW_AMT', true, 50, '{"minAmount": 10000000}', 'migration', now());
