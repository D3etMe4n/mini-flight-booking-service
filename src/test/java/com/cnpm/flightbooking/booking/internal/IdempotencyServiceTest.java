package com.cnpm.flightbooking.booking.internal;

import com.cnpm.flightbooking.booking.dto.BookingRequest;
import com.cnpm.flightbooking.booking.dto.BookingResponse;
import com.cnpm.flightbooking.booking.exception.IdempotencyConflictException;
import com.cnpm.flightbooking.payment.CustomerType;
import com.cnpm.flightbooking.payment.PaymentMethod;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Collections;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class IdempotencyServiceTest {

    @Mock
    private IdempotencyRecordRepository repository;

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private final JsonMapper jsonMapper = JsonMapper.builder().findAndAddModules().build();
    private IdempotencyService idempotencyService;
    private BookingRequest sampleRequest;

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        idempotencyService = new IdempotencyService(repository, redisTemplate, jsonMapper, Duration.ofSeconds(30));

        sampleRequest = BookingRequest.builder()
                .flightId(1L)
                .seatNumber("1A")
                .customerName("John Doe")
                .customerEmail("john@example.com")
                .customerPhone("0987654321")
                .customerType(CustomerType.STANDARD)
                .paymentMethod(PaymentMethod.VNPAY)
                .rewardPoints(0)
                .isHoliday(false)
                .build();
    }

    @Test
    @DisplayName("computeRequestHash() produces deterministic SHA-256 and changes when payload changes")
    void shouldComputeDeterministicHash() {
        String h1 = idempotencyService.computeRequestHash(sampleRequest);
        String h2 = idempotencyService.computeRequestHash(sampleRequest);

        BookingRequest differentSeat = BookingRequest.builder()
                .flightId(1L)
                .seatNumber("1B")
                .customerName("John Doe")
                .customerEmail("john@example.com")
                .customerPhone("0987654321")
                .customerType(CustomerType.STANDARD)
                .paymentMethod(PaymentMethod.VNPAY)
                .rewardPoints(0)
                .isHoliday(false)
                .build();
        String h3 = idempotencyService.computeRequestHash(differentSeat);

        assertThat(h1).hasSize(64).isEqualTo(h2).isNotEqualTo(h3);
    }

    @Test
    @DisplayName("findExistingResponse() replays saved response when hash matches")
    void shouldReplayWhenHashMatches() {
        BookingResponse response = BookingResponse.builder()
                .bookingCode("PNR-123456")
                .status("CONFIRMED")
                .chargedAmount(new BigDecimal("1500000.00"))
                .message("OK")
                .build();

        IdempotencyRecord record = IdempotencyRecord.builder()
                .idempotencyKey("key-1")
                .requestHash("hash-1")
                .bookingCode("PNR-123456")
                .responsePayload(jsonMapper.writeValueAsString(response))
                .build();

        when(repository.findById("key-1")).thenReturn(Optional.of(record));

        Optional<BookingResponse> result = idempotencyService.findExistingResponse("key-1", "hash-1");

        assertThat(result).isPresent();
        assertThat(result.get().bookingCode()).isEqualTo("PNR-123456");
    }

    @Test
    @DisplayName("findExistingResponse() throws IdempotencyConflictException when hash mismatches")
    void shouldThrowConflictWhenHashMismatches() {
        IdempotencyRecord record = IdempotencyRecord.builder()
                .idempotencyKey("key-1")
                .requestHash("hash-1")
                .bookingCode("PNR-123456")
                .responsePayload("{}")
                .build();

        when(repository.findById("key-1")).thenReturn(Optional.of(record));

        assertThatThrownBy(() -> idempotencyService.findExistingResponse("key-1", "different-hash"))
                .isInstanceOf(IdempotencyConflictException.class);
    }

    @Test
    @DisplayName("acquireInFlightLock() throws IdempotencyConflictException when key already locked")
    void shouldThrowWhenInFlightLockUnavailable() {
        when(valueOperations.setIfAbsent(eq("booking:idempotency:key-1"), anyString(), eq(Duration.ofSeconds(30))))
                .thenReturn(false);

        assertThatThrownBy(() -> idempotencyService.acquireInFlightLock("key-1"))
                .isInstanceOf(IdempotencyConflictException.class);
    }

    @Test
    @DisplayName("releaseInFlightLock() executes Lua compare-and-delete script")
    void shouldReleaseInFlightLockViaLua() {
        idempotencyService.releaseInFlightLock("key-1", "token-1");

        verify(redisTemplate).execute(
                any(RedisScript.class),
                eq(Collections.singletonList("booking:idempotency:key-1")),
                eq("token-1")
        );
    }

    @Test
    @DisplayName("saveCompleted() serializes response and persists IdempotencyRecord")
    void shouldPersistCompletedRecord() {
        BookingResponse response = BookingResponse.builder()
                .bookingCode("PNR-999999")
                .status("CONFIRMED")
                .chargedAmount(new BigDecimal("1200000"))
                .message("OK")
                .build();

        idempotencyService.saveCompleted("key-9", "hash-9", response);

        ArgumentCaptor<IdempotencyRecord> captor = ArgumentCaptor.forClass(IdempotencyRecord.class);
        verify(repository).save(captor.capture());
        assertThat(captor.getValue().getIdempotencyKey()).isEqualTo("key-9");
        assertThat(captor.getValue().getBookingCode()).isEqualTo("PNR-999999");
        assertThat(captor.getValue().getResponsePayload()).contains("PNR-999999");
    }
}
