package com.flight.config;

import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.caffeine.CaffeineCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.data.redis.serializer.StringRedisSerializer;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

@Configuration
@EnableCaching
public class CacheConfig {

    @Value("${cache.caffeine.max-size:2000}")
    private int caffeineMaxSize;

    @Value("${cache.caffeine.ttl-seconds:300}")
    private int caffeineTtlSeconds;

    @Value("${cache.redis.default-ttl-minutes:30}")
    private int redisDefaultTtlMinutes;

    @Value("${cache.redis.seat-layout-ttl-minutes:60}")
    private int redisSeatLayoutTtlMinutes;

    @Bean
    @Primary
    public CacheManager caffeineCacheManager() {
        CaffeineCacheManager manager = new CaffeineCacheManager();
        manager.setCaffeine(Caffeine.newBuilder()
                .maximumSize(caffeineMaxSize)
                .expireAfterWrite(caffeineTtlSeconds, TimeUnit.SECONDS)
                .recordStats());
        manager.setCacheNames(java.util.List.of(
                "flightSearch", "flightDetail", "seatLayout", "priceCalendar",
                "airports", "airlines", "flightSchedule",
                // Airport / aircraft list caches used by admin CRUD endpoints.
                // Referenced by @Cacheable/@CacheEvict in AirportService & AircraftService.
                "airportList", "aircraftList", "allAircraft",
                // Demand forecast caches used by DemandForecastService.
                // @Cacheable on predictDemand() and getAvailableRoutes().
                "demandPredictions", "demandRoutes",
                // Popular-destination / popular-route aggregation caches.
                // Backed by JOIN+GROUP BY over the 170K-row flights table; results are
                // stable between preloader cron runs, so a 5-minute TTL is safe.
                "popularDestinations", "popularRoutes",
                // Enabled-route set from the routes table (V67), consumed by
                // preloader / coverage-fill / on-demand generation gate.
                // @Cacheable on RouteService.listEnabledRoutes(), evicted on writes.
                "enabledRoutes",
                // Enabled pricing-rule set from the pricing_rules table (V68),
                // consumed by PricingService at flight-generation time.
                // @Cacheable on PricingRuleService.listEnabledRules(), evicted on writes.
                "enabledPricingRules",
                // Admin dashboard caches (short-lived, ~15s TTL would be ideal but Caffeine
                // uses the global ttl-seconds config; these are read-heavy aggregation queries
                // polled every 15-60s by the admin UI).
                "dashboardStats", "recentActivity", "opsDashboard"));
        return manager;
    }

    @Bean
    public CacheManager redisCacheManager(RedisConnectionFactory connectionFactory) {
        RedisCacheConfiguration config = RedisCacheConfiguration.defaultCacheConfig()
                .entryTtl(Duration.ofMinutes(redisDefaultTtlMinutes))
                .computePrefixWith(cacheName -> "cache:" + cacheName)
                .serializeKeysWith(RedisSerializationContext.SerializationPair
                        .fromSerializer(new StringRedisSerializer()))
                .serializeValuesWith(RedisSerializationContext.SerializationPair
                        .fromSerializer(new GenericJackson2JsonRedisSerializer()))
                .disableCachingNullValues();

        return RedisCacheManager.builder(connectionFactory)
                .cacheDefaults(config)
                .withCacheConfiguration("flightSeatLayout",
                        RedisCacheConfiguration.defaultCacheConfig()
                                .entryTtl(Duration.ofMinutes(redisSeatLayoutTtlMinutes))
                                .computePrefixWith(cacheName -> "seat:" + cacheName))
                .build();
    }
}