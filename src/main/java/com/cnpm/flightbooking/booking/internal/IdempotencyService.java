package com.cnpm.flightbooking.booking.internal;

import com.cnpm.flightbooking.booking.dto.BookingRequest;
import com.cnpm.flightbooking.booking.dto.BookingResponse;
import com.cnpm.flightbooking.booking.exception.IdempotencyConflictException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Collections;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
class IdempotencyService {

    private static final String KEY_PREFIX = "booking:idempotency:";
    private static final DefaultRedisScript<Long> COMPARE_AND_DELETE_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class
    );

    private final IdempotencyRecordRepository repository;
    private final StringRedisTemplate redisTemplate;
    private final JsonMapper jsonMapper;
    private final Duration lockTtl;

    IdempotencyService(IdempotencyRecordRepository repository,
                       StringRedisTemplate redisTemplate,
                       JsonMapper jsonMapper,
                       @Value("${app.idempotency.lock-ttl:PT30S}") Duration lockTtl) {
        this.repository = repository;
        this.redisTemplate = redisTemplate;
        this.jsonMapper = jsonMapper;
        this.lockTtl = lockTtl;
    }

    String computeRequestHash(BookingRequest request) {
        String canonical = String.join("|",
                String.valueOf(request.flightId()),
                String.valueOf(request.seatNumber()),
                String.valueOf(request.customerName()),
                String.valueOf(request.customerEmail()),
                String.valueOf(request.customerPhone()),
                String.valueOf(request.customerType()),
                String.valueOf(request.paymentMethod()),
                String.valueOf(request.rewardPoints()),
                String.valueOf(request.isHoliday()),
                String.valueOf(request.holdToken())
        );
        try {
            byte[] hashBytes = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashBytes);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    Optional<BookingResponse> findExistingResponse(String idempotencyKey, String requestHash) {
        return repository.findById(idempotencyKey).map(record -> {
            if (!record.getRequestHash().equals(requestHash)) {
                throw new IdempotencyConflictException(
                        "Idempotency-Key '" + idempotencyKey + "' was already used with a different booking payload"
                );
            }
            return jsonMapper.readValue(record.getResponsePayload(), BookingResponse.class);
        });
    }

    String acquireInFlightLock(String idempotencyKey) {
        String token = UUID.randomUUID().toString();
        Boolean acquired = redisTemplate.opsForValue()
                .setIfAbsent(KEY_PREFIX + idempotencyKey, token, lockTtl);
        if (!Boolean.TRUE.equals(acquired)) {
            throw new IdempotencyConflictException(
                    "A booking request with Idempotency-Key '" + idempotencyKey + "' is already in progress"
            );
        }
        return token;
    }

    void releaseInFlightLock(String idempotencyKey, String token) {
        if (idempotencyKey == null || token == null) {
            return;
        }
        String key = KEY_PREFIX + idempotencyKey;
        try {
            redisTemplate.execute(
                    COMPARE_AND_DELETE_SCRIPT,
                    Collections.singletonList(key),
                    token
            );
        } catch (Exception ex) {
            log.warn("Failed to release idempotency in-flight lock for key {}: {}", key, ex.getMessage());
        }
    }

    void saveCompleted(String idempotencyKey, String requestHash, BookingResponse response) {
        String payload = jsonMapper.writeValueAsString(response);
        IdempotencyRecord record = IdempotencyRecord.builder()
                .idempotencyKey(idempotencyKey)
                .requestHash(requestHash)
                .bookingCode(response.bookingCode())
                .responsePayload(payload)
                .build();
        repository.save(record);
    }
}
