-- KEYS[1] = acc:dev:{deviceId}
-- ARGV[1] = accountId đang giao dịch
-- ARGV[2] = mốc đầu cửa sổ (epoch ms)
local count = redis.call('ZCOUNT', KEYS[1], ARGV[2], '+inf')
local lastUsed = redis.call('ZSCORE', KEYS[1], ARGV[1])
if (not lastUsed) or tonumber(lastUsed) < tonumber(ARGV[2]) then
    count = count + 1
end
return count
