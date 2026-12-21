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
class RedisDeviceAccounts implements DeviceAccounts {

    private static final RedisScript<Long> ADD =
            RedisScript.of(new ClassPathResource("scripts/device-accounts-add.lua"), Long.class);
    private static final RedisScript<Long> COUNT =
            RedisScript.of(new ClassPathResource("scripts/device-accounts-count.lua"), Long.class);

    private final StringRedisTemplate redis;
    private final Duration window;

    RedisDeviceAccounts(StringRedisTemplate redis,
                        @Value("${app.features.device-accounts-days}") long windowDays) {
        this.redis = redis;
        this.window = Duration.ofDays(windowDays);
    }

    @Override
    public long countIncluding(String deviceId, String accountId, Instant at) {
        Long count = redis.execute(COUNT, List.of(key(deviceId)),
                accountId,
                String.valueOf(at.minus(window).toEpochMilli()));
        if (count == null) {
            throw new IllegalStateException("No result from device-accounts-count.lua");
        }
        return count;
    }

    @Override
    public void recordUse(String deviceId, String accountId, Instant at) {
        redis.execute(ADD, List.of(key(deviceId)),
                accountId,
                String.valueOf(at.toEpochMilli()),
                String.valueOf(window.toMillis()));
    }

    private static String key(String deviceId) {
        return "acc:dev:" + deviceId;
    }
}
