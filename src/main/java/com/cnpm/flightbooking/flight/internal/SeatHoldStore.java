package com.cnpm.flightbooking.flight.internal;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Slf4j
@Component
@RequiredArgsConstructor
class SeatHoldStore {

    private static final DefaultRedisScript<Long> COMPARE_AND_DELETE_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class
    );

    private final StringRedisTemplate redisTemplate;

    boolean tryAcquire(Long flightId, String seatNumber, String token, Duration ttl) {
        String key = buildKey(flightId, seatNumber);
        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(key, token, ttl);
        return Boolean.TRUE.equals(acquired);
    }

    boolean isOwnedBy(Long flightId, String seatNumber, String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        String currentToken = redisTemplate.opsForValue().get(buildKey(flightId, seatNumber));
        return token.equals(currentToken);
    }

    boolean releaseIfOwned(Long flightId, String seatNumber, String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        String key = buildKey(flightId, seatNumber);
        try {
            Long deleted = redisTemplate.execute(
                    COMPARE_AND_DELETE_SCRIPT,
                    Collections.singletonList(key),
                    token
            );
            return Long.valueOf(1L).equals(deleted);
        } catch (Exception ex) {
            log.warn("Failed to release Redis seat hold for key {}: {}", key, ex.getMessage());
            return false;
        }
    }

    Set<String> findHeldSeatNumbers(Long flightId, List<String> seatNumbers) {
        if (seatNumbers == null || seatNumbers.isEmpty()) {
            return Collections.emptySet();
        }
        List<String> keys = seatNumbers.stream()
                .map(seat -> buildKey(flightId, seat))
                .toList();
        List<String> values = redisTemplate.opsForValue().multiGet(keys);
        if (values == null) {
            return Collections.emptySet();
        }
        Set<String> heldSeats = new HashSet<>();
        for (int i = 0; i < seatNumbers.size() && i < values.size(); i++) {
            if (values.get(i) != null) {
                heldSeats.add(seatNumbers.get(i));
            }
        }
        return heldSeats;
    }

    static String buildKey(Long flightId, String seatNumber) {
        return "flight:" + flightId + ":seat:" + seatNumber + ":hold";
    }
}
