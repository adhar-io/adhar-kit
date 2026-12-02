package com.adhar.adharkit.cache.quarkus;

import com.adhar.adharkit.cache.api.CacheService;
import com.adhar.kit.commons.framework.Framework;
import com.adhar.kit.commons.framework.FrameworkAdapter;
import io.quarkus.cache.Cache;
import io.quarkus.cache.CacheManager;
import io.quarkus.cache.CaffeineCache;
import io.quarkus.cache.redis.runtime.RedisCache;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Quarkus implementation of Cache Service.
 *
 * <p>This adapter integrates with Quarkus Cache extension which supports
 * Caffeine for local caching and Redis for distributed caching.</p>
 *
 * <p><b>Quarkus Configuration Example (application.properties):</b></p>
 * <pre>
 * quarkus.cache.enabled=true
 * quarkus.cache.type=caffeine
 *
 * # Cache-specific settings
 * quarkus.cache.caffeine."users".initial-capacity=100
 * quarkus.cache.caffeine."users".maximum-size=1000
 * quarkus.cache.caffeine."users".expire-after-write=10M
 * </pre>
 *
 * <p><b>Usage with Quarkus Cache annotations:</b></p>
 * <pre>{@code
 * @CacheResult(cacheName = "users")
 * public User findUser(String userId) {
 *     return userRepository.find(userId);
 * }
 *
 * @CacheInvalidate(cacheName = "users")
 * public void updateUser(String userId, User user) {
 *     userRepository.update(userId, user);
 * }
 * }</pre>
 *
 * <p><b>Quarkus 4.x:</b> built against the {@code quarkus-cache-api} contract, where
 * {@link Cache#get} returns a Mutiny {@code Uni}. Reads and writes go through the
 * backend's own operations ({@link CaffeineCache} or the Redis cache), so a {@code put}
 * overwrites, a miss is never cached as {@code null}, and per-entry TTLs are honoured.
 * {@code quarkus-redis-cache} is optional: its types are only touched when present.</p>
 *
 * <p>Per-entry TTL ({@link #put(String, Object, Object, Duration)}) on a Caffeine cache
 * requires opting in per cache; without it the cache-level expiry applies:</p>
 * <pre>
 * quarkus.cache.caffeine."users".per-item-expiration=true
 * </pre>
 *
 * @author Adhar Platform Team
 * @since 1.1.0
 */
@Slf4j
@ApplicationScoped
public class QuarkusCacheAdapter implements FrameworkAdapter<CacheService>, CacheService {

    /** quarkus-redis-cache is optional; never load its types unless it is on the classpath. */
    private static final boolean REDIS_CACHE_PRESENT =
            isPresent("io.quarkus.cache.redis.runtime.RedisCache");

    @Inject
    CacheManager cacheManager;

    @Override
    public Framework getSupportedFramework() {
        return Framework.QUARKUS;
    }

    @Override
    public CacheService getService() {
        return this;
    }

    @Override
    public <T> Optional<T> get(String cacheName, Object key, Class<T> type) {
        try {
            Optional<Cache> cache = cache(cacheName);
            if (cache.isEmpty()) {
                return Optional.empty();
            }
            return Optional.ofNullable(lookup(cache.get(), key, type))
                    .filter(type::isInstance)
                    .map(type::cast);
        } catch (Exception e) {
            log.error("Error retrieving from cache '{}'", cacheName, e);
            return Optional.empty();
        }
    }

    @Override
    public void put(String cacheName, Object key, Object value) {
        put(cacheName, key, value, null);
    }

    @Override
    public void put(String cacheName, Object key, Object value, Duration ttl) {
        try {
            Optional<Cache> found = cache(cacheName);
            if (found.isEmpty()) {
                return;
            }
            Cache cache = found.get();
            if (cache instanceof CaffeineCache caffeine) {
                putCaffeine(cacheName, caffeine, key, value, ttl);
            } else if (Redis.supports(cache)) {
                Redis.put(cache, key, value, ttl);
            } else {
                log.warn("Cache '{}' ({}) does not support explicit put", cacheName,
                        cache.getClass().getName());
                return;
            }
            log.debug("Cached value for key '{}' in cache '{}'", key, cacheName);
        } catch (Exception e) {
            log.error("Error putting value in cache '{}'", cacheName, e);
        }
    }

    @Override
    public boolean putIfAbsent(String cacheName, Object key, Object value) {
        try {
            Optional<Cache> cache = cache(cacheName);
            if (cache.isEmpty()) {
                return false;
            }
            // The loader only runs on a miss, so this is atomic per key.
            AtomicBoolean stored = new AtomicBoolean();
            cache.get().get(key, k -> {
                stored.set(true);
                return value;
            }).await().indefinitely();
            return stored.get();
        } catch (Exception e) {
            log.error("Error in putIfAbsent on cache '{}'", cacheName, e);
            return false;
        }
    }

    @Override
    public <T> T getOrCompute(String cacheName, Object key, Class<T> type, Callable<T> valueLoader) {
        try {
            Optional<Cache> found = cache(cacheName);
            if (found.isEmpty()) {
                log.warn("Cache '{}' not found, computing value directly", cacheName);
                return valueLoader.call();
            }
            Cache cache = found.get();
            java.util.function.Function<Object, T> loader = k -> {
                try {
                    return valueLoader.call();
                } catch (Exception e) {
                    throw new CompletionException(e);
                }
            };
            return Redis.supports(cache)
                    ? Redis.get(cache, key, type, loader)
                    : cache.<Object, T>get(key, loader).await().indefinitely();
        } catch (Exception e) {
            log.error("Failed to get or compute value for key '{}'", key, e);
            Throwable cause = e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
            throw new RuntimeException("Failed to get or compute value", cause);
        }
    }

    @Override
    public void evict(String cacheName, Object key) {
        try {
            Optional<Cache> cache = cache(cacheName);
            if (cache.isEmpty()) {
                return;
            }
            cache.get().invalidate(key).await().indefinitely();
            log.debug("Evicted key '{}' from cache '{}'", key, cacheName);
        } catch (Exception e) {
            log.error("Error evicting key from cache '{}'", cacheName, e);
        }
    }

    @Override
    public void clear(String cacheName) {
        try {
            Optional<Cache> cache = cache(cacheName);
            if (cache.isEmpty()) {
                return;
            }
            cache.get().invalidateAll().await().indefinitely();
            log.info("Cleared cache '{}'", cacheName);
        } catch (Exception e) {
            log.error("Error clearing cache '{}'", cacheName, e);
        }
    }

    @Override
    public boolean contains(String cacheName, Object key) {
        try {
            Optional<Cache> cache = cache(cacheName);
            return cache.isPresent() && lookup(cache.get(), key, null) != null;
        } catch (Exception e) {
            log.error("Error checking key in cache '{}'", cacheName, e);
            return false;
        }
    }

    @Override
    public long size(String cacheName) {
        Optional<Cache> cache = cache(cacheName);
        if (cache.isPresent() && cache.get() instanceof CaffeineCache caffeine) {
            return caffeine.keySet().size();
        }
        // Redis (and other remote backends) do not expose a per-cache entry count.
        return -1;
    }

    private Optional<Cache> cache(String cacheName) {
        Optional<Cache> cache = cacheManager.getCache(cacheName);
        if (cache.isEmpty()) {
            log.warn("Cache '{}' not found", cacheName);
        }
        return cache;
    }

    /**
     * Quarkus 4 only honours a per-entry TTL on caches with
     * {@code quarkus.cache.caffeine."<name>".per-item-expiration=true}; otherwise it throws.
     * Fall back to the cache-level expiry rather than dropping the write.
     */
    private static void putCaffeine(String cacheName, CaffeineCache caffeine, Object key, Object value,
                                    Duration ttl) {
        CompletableFuture<Object> future = CompletableFuture.completedFuture(value);
        if (ttl == null) {
            caffeine.put(key, future);
            return;
        }
        try {
            caffeine.put(key, future, ttl);
        } catch (UnsupportedOperationException e) {
            log.warn("Per-entry TTL ignored for cache '{}': set quarkus.cache.caffeine.\"{}\""
                    + ".per-item-expiration=true to enable it; using the cache-level expiry", cacheName, cacheName);
            caffeine.put(key, future);
        }
    }

    /** Reads without loading, so a miss is never stored. {@code type} may be null. */
    private static Object lookup(Cache cache, Object key, Class<?> type) {
        if (cache instanceof CaffeineCache caffeine) {
            CompletableFuture<Object> future = caffeine.getIfPresent(key);
            return future == null ? null : future.join();
        }
        if (Redis.supports(cache)) {
            return Redis.getOrNull(cache, key, type);
        }
        throw new UnsupportedOperationException("Unsupported Quarkus cache implementation: "
                + cache.getClass().getName());
    }

    private static boolean isPresent(String className) {
        try {
            Class.forName(className, false, QuarkusCacheAdapter.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /**
     * Redis-specific operations, isolated so {@link RedisCache} is only resolved when
     * quarkus-redis-cache is on the classpath.
     */
    private static final class Redis {

        static boolean supports(Cache cache) {
            return REDIS_CACHE_PRESENT && cache instanceof RedisCache;
        }

        static Object getOrNull(Cache cache, Object key, Class<?> type) {
            RedisCache redis = (RedisCache) cache;
            return (type == null || type == Object.class
                    ? redis.getOrNull(key)
                    : redis.getOrNull(key, type)).await().indefinitely();
        }

        static void put(Cache cache, Object key, Object value, Duration ttl) {
            RedisCache redis = (RedisCache) cache;
            (ttl == null ? redis.put(key, value) : redis.put(key, value, ttl)).await().indefinitely();
        }

        static <T> T get(Cache cache, Object key, Class<T> type,
                         java.util.function.Function<Object, T> loader) {
            return ((RedisCache) cache).get(key, type, loader).await().indefinitely();
        }
    }
}
