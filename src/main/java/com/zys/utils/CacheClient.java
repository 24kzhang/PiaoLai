package com.zys.utils;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;

import static com.zys.utils.RedisConstants.CACHE_NULL_TTL;

@Component
public class CacheClient {
    private final StringRedisTemplate redis;
    private final RedissonClient redisson;
    private final Cache<String, Object> local = Caffeine.newBuilder()
            .maximumSize(4096)
            .expireAfterWrite(15, TimeUnit.SECONDS)
            .build();

    public CacheClient(StringRedisTemplate redis, RedissonClient redisson) {
        this.redis = redis;
        this.redisson = redisson;
    }

    @SuppressWarnings("unchecked")
    public <T> T getLocal(String key, Supplier<T> loader) {
        // 同一个 Redis 键的加载结果始终使用同一种类型。
        return (T) local.get(key, ignored -> loader.get());
    }

    public <R, ID> R queryWithPassThrough(String prefix, ID id, Class<R> type,
                                           Function<ID, R> dbFallback, long time, TimeUnit unit) {
        String key = prefix + id;
        return getLocal(key, () -> load(key, type, () -> dbFallback.apply(id), time, unit));
    }

    private <T> T load(String key, Class<T> type, Supplier<T> dbFallback, long time, TimeUnit unit) {
        String json = redis.opsForValue().get(key);
        T cached = readValue(json, type);
        if (cached != null || isEmptyMarker(json)) {
            return cached;
        }
        return withKeyLock(key, () -> {
            // 等待期间其他实例可能已回填，拿到锁后先再次检查 Redis。
            String currentJson = redis.opsForValue().get(key);
            T current = readValue(currentJson, type);
            if (current != null || isEmptyMarker(currentJson)) {
                return current;
            }
            T value = dbFallback.get();
            if (value == null) {
                redis.opsForValue().set(key, "", CACHE_NULL_TTL, TimeUnit.MINUTES);
            } else {
                redis.opsForValue().set(key, JSONUtil.toJsonStr(value), time, unit);
            }
            return value;
        });
    }

    private boolean isEmptyMarker(String json) {
        return json != null && json.trim().isEmpty();
    }

    private <T> T readValue(String json, Class<T> type) {
        if (json == null || isEmptyMarker(json)) {
            return null;
        }
        JSONObject cached = JSONUtil.parseObj(json);
        if (!cached.containsKey("expireTime")) {
            return JSONUtil.toBean(cached, type);
        }
        // 兼容旧版 Redis 中的逻辑过期数据。
        RedisData legacy = JSONUtil.toBean(cached, RedisData.class);
        if (legacy.getExpireTime() != null && legacy.getExpireTime().isAfter(LocalDateTime.now())
                && legacy.getData() instanceof JSONObject) {
            return JSONUtil.toBean((JSONObject) legacy.getData(), type);
        }
        return null;
    }

    public void setWithLogicalExpire(String key, Object value, long time, TimeUnit unit) {
        RedisData data = new RedisData();
        data.setData(value);
        data.setExpireTime(LocalDateTime.now().plusSeconds(unit.toSeconds(time)));
        local.asMap().compute(key, (ignored, previous) -> {
            withKeyLock(key, () -> {
                redis.opsForValue().set(key, JSONUtil.toJsonStr(data));
                return null;
            });
            return null;
        });
    }

    public void evict(String key) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    evictNow(key);
                }
            });
        } else {
            evictNow(key);
        }
    }

    private void evictNow(String key) {
        // 同时与本地回填及其他实例的 Redis 回填串行。
        local.asMap().compute(key, (ignored, previous) -> {
            withKeyLock(key, () -> redis.delete(key));
            return null;
        });
    }

    private <T> T withKeyLock(String key, Supplier<T> action) {
        RLock lock = redisson.getLock("lock:" + key);
        lock.lock();
        try {
            return action.get();
        } finally {
            lock.unlock();
        }
    }
}
