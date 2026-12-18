package com.fraudsentinel.scoring.feature;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

@Component
class RedisDeviceHistory implements DeviceHistory {

    private static final RedisScript<Long> SCRIPT =
        RedisScript.of(new ClassPathResource("scripts/device-seen.lua"), Long.class);

    private final StringRedisTemplate redis;
    private final Duration retention;

    RedisDeviceHistory(StringRedisTemplate redis,
                       @Value("${app.features.known-device-days}") long knownDeviceDays) {
        this.redis = redis;
        this.retention = Duration.ofDays(knownDeviceDays);
    }

    @Override
    public boolean isKnown(String accountId, String deviceId, Instant at) {
        Object lastSeen = redis.opsForHash().get(key(accountId), deviceId);
        if (lastSeen == null) {
            return false;
        }
        return Long.parseLong(lastSeen.toString()) >= at.minus(retention).toEpochMilli();
    }

    @Override
    public void recordUse(String accountId, String deviceId, Instant at) {
        redis.execute(SCRIPT, List.of(key(accountId)),
            deviceId,
            String.valueOf(at.toEpochMilli()),
            String.valueOf(retention.toMillis()));
    }

    private static String key(String accountId) {
        return "dev:acc:" + accountId;
    }
}
