package com.flight.config;

import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

/**
 * Redisson client configuration for reentrant distributed locks.
 *
 * <p>Uses the same Redis server as {@code spring.data.redis.*} properties.
 * A single-server setup is sufficient for the current deployment model.</p>
 */
@Configuration
public class RedissonConfig {

    /** Redisson 连接池最大连接数。 */
    private static final int CONNECTION_POOL_SIZE = 64;
    /** Redisson 连接池最小空闲连接数。 */
    private static final int CONNECTION_MINIMUM_IDLE_SIZE = 16;

    @Bean(destroyMethod = "shutdown")
    public RedissonClient redissonClient(
            @Value("${spring.data.redis.host:localhost}") String host,
            @Value("${spring.data.redis.port:6379}") int port,
            @Value("${spring.data.redis.password:}") String password) {

        Config config = new Config();
        config.useSingleServer()
                .setAddress("redis://" + host + ":" + port)
                .setPassword(StringUtils.hasText(password) ? password : null)
                .setConnectionPoolSize(CONNECTION_POOL_SIZE)
                .setConnectionMinimumIdleSize(CONNECTION_MINIMUM_IDLE_SIZE);
        return Redisson.create(config);
    }
}