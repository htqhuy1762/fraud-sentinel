-- KEYS[1] = key
-- ARGV[1] = value mà key phải đang giữ thì mới được xóa
-- GET và DEL trong một script nên không có lệnh nào chen vào giữa
if redis.call('GET', KEYS[1]) == ARGV[1] then
    return redis.call('DEL', KEYS[1])
end
return 0
