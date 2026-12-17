package com.innbucks.loyaltyservice.service;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * Fixed-window counters in Redis (2026-12-17): the per-caller lookup budgets
 * ({@link LookupBudget}) and the QR consume-miss budget ({@link QrLimits}).
 *
 * <p>ONE Lua script ({@link #COUNT}) counts the request on every key and gives
 * each key its TTL in the same call, re-setting it on a key found without one,
 * so a key never outlives its window (the {@code noeviction} rule: never an
 * INCR and a separate EXPIRE). A window starts at the first count in it and
 * lasts its TTL. Every call counts, a refused one included: a refusal that
 * costs nothing is no limit, and a fixed window still ends on time.
 *
 * <p>Answers {@code null} when Redis is absent or fails; every caller then
 * FAILS OPEN and counts that on its own metric.
 */
@Component
public class FixedWindowCounter {

    /**
     * KEYS = the windows; ARGV[i] = KEYS[i]'s length in ms. Returns, per key,
     * its count after this one and its remaining TTL in ms.
     */
    static final RedisScript<List> COUNT = new DefaultRedisScript<>("""
            local out = {}
            for i = 1, #KEYS do
              local c = redis.call('INCR', KEYS[i])
              local t = redis.call('PTTL', KEYS[i])
              if t < 0 then
                redis.call('PEXPIRE', KEYS[i], ARGV[i])
                t = tonumber(ARGV[i])
              end
              out[#out + 1] = c
              out[#out + 1] = t
            end
            return out
            """, List.class);

    /** One window after this count: how many it holds, and how long it has left. */
    public record Window(long count, long ttlMillis) {
    }

    private final ObjectProvider<StringRedisTemplate> redisProvider;

    public FixedWindowCounter(ObjectProvider<StringRedisTemplate> redisProvider) {
        this.redisProvider = redisProvider;
    }

    /**
     * Counts one request on each key.
     *
     * @return one {@link Window} per key, in order, or {@code null} when Redis
     *         could not answer (the caller fails open)
     */
    public List<Window> count(List<String> keys, List<Duration> windows) {
        if (keys.size() != windows.size()) {
            throw new IllegalArgumentException("one window per key");
        }
        if (keys.isEmpty()) {
            return List.of();
        }
        StringRedisTemplate redis = redisProvider == null ? null : redisProvider.getIfAvailable();
        if (redis == null) {
            return null;
        }
        Object[] args = windows.stream().map(w -> Long.toString(Math.max(1, w.toMillis()))).toArray();
        List<?> raw;
        try {
            raw = redis.execute(COUNT, keys, args);
        } catch (RuntimeException e) {
            return null;
        }
        if (raw == null || raw.size() != keys.size() * 2) {
            return null;
        }
        List<Window> out = new ArrayList<>(keys.size());
        for (int i = 0; i < keys.size(); i++) {
            Object c = raw.get(2 * i);
            Object t = raw.get(2 * i + 1);
            if (!(c instanceof Number count) || !(t instanceof Number ttl)) {
                return null;
            }
            out.add(new Window(count.longValue(), ttl.longValue()));
        }
        return out;
    }

    /** First 32 hex of SHA-256: keeps ids and phones out of the keyspace. */
    static String ref(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 32);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
