package com.fraudsentinel.scoring.blacklist;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Component
class RedisBlacklistLookup implements BlacklistLookup {

    private final StringRedisTemplate redis;

    RedisBlacklistLookup(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public Set<BlacklistKey> findBlacklisted(List<BlacklistKey> keys) {
        if (keys.isEmpty()) {
            return Set.of();
        }
        List<String> redisKeys = keys.stream()
            .map(k -> BlacklistEntry.redisKey(k.type(), k.value()))
            .toList();

        // MGET trả về danh sách CÙNG THỨ TỰ với redisKeys; key không tồn tại → null
        List<String> values = redis.opsForValue().multiGet(redisKeys);
        if (values == null) {
            throw new IllegalStateException("MGET returned null (called inside a pipeline/transaction?)");
        }

        Set<BlacklistKey> hits = new LinkedHashSet<>();
        for (int i = 0; i < keys.size(); i++) {
            if (values.get(i) != null) {
                hits.add(keys.get(i));
            }
        }
        return hits;
    }
}
