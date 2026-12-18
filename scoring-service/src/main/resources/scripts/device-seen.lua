-- KEYS[1] = dev:acc:{accountId}
-- ARGV[1] = deviceId
-- ARGV[2] = thời điểm dùng (epoch ms, event time)
-- ARGV[3] = ttl của cả key (ms)
local current = redis.call('HGET', KEYS[1], ARGV[1])
if (not current) or tonumber(current) < tonumber(ARGV[2]) then
    redis.call('HSET', KEYS[1], ARGV[1], ARGV[2])
end
redis.call('PEXPIRE', KEYS[1], tonumber(ARGV[3]))
return 1
