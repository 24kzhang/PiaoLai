package com.zys.config;

import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

@Configuration
public class RedissonConfig {
    @Bean
    public RedissonClient redissonClient(RedisProperties redis) {
        Config config = new Config();
        String scheme = redis.isSsl() ? "rediss://" : "redis://";
        config.useSingleServer()
                .setAddress(scheme + redis.getHost() + ":" + redis.getPort())
                .setDatabase(redis.getDatabase())
                .setPassword(StringUtils.hasText(redis.getPassword()) ? redis.getPassword() : null);
        return Redisson.create(config);
    }
}
