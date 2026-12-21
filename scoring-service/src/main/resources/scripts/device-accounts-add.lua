-- KEYS[1] = acc:dev:{deviceId}
-- ARGV[1] = accountId
-- ARGV[2] = thời điểm dùng (epoch ms, event time)
-- ARGV[3] = độ dài cửa sổ (ms), cũng là ttl của cả key
redis.call('ZADD', KEYS[1], 'GT', ARGV[2], ARGV[1])
redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', '(' .. (tonumber(ARGV[2]) - tonumber(ARGV[3])))
redis.call('PEXPIRE', KEYS[1], ARGV[3])
return 1
