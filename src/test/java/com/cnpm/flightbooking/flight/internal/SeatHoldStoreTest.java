package com.cnpm.flightbooking.flight.internal;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SeatHoldStoreTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private SeatHoldStore seatHoldStore;

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        seatHoldStore = new SeatHoldStore(redisTemplate);
    }

    @Test
    @DisplayName("tryAcquire() handles true, false, and null Redis responses safely")
    void shouldHandleAcquireResponses() {
        when(valueOperations.setIfAbsent("flight:1:seat:1A:hold", "tok", Duration.ofMinutes(10)))
                .thenReturn(Boolean.TRUE)
                .thenReturn(Boolean.FALSE)
                .thenReturn(null);

        assertThat(seatHoldStore.tryAcquire(1L, "1A", "tok", Duration.ofMinutes(10))).isTrue();
        assertThat(seatHoldStore.tryAcquire(1L, "1A", "tok", Duration.ofMinutes(10))).isFalse();
        assertThat(seatHoldStore.tryAcquire(1L, "1A", "tok", Duration.ofMinutes(10))).isFalse();
    }

    @Test
    @DisplayName("isOwnedBy() validates matching token and rejects null/blank/mismatch")
    void shouldVerifyOwnership() {
        when(valueOperations.get("flight:1:seat:1A:hold")).thenReturn("tok-1");

        assertThat(seatHoldStore.isOwnedBy(1L, "1A", "tok-1")).isTrue();
        assertThat(seatHoldStore.isOwnedBy(1L, "1A", "tok-other")).isFalse();
        assertThat(seatHoldStore.isOwnedBy(1L, "1A", null)).isFalse();
        assertThat(seatHoldStore.isOwnedBy(1L, "1A", "  ")).isFalse();
    }

    @Test
    @DisplayName("releaseIfOwned() executes Lua script and returns true only when deleted == 1")
    void shouldReleaseOnlyWhenOwned() {
        when(redisTemplate.execute(any(RedisScript.class), eq(Collections.singletonList("flight:1:seat:1A:hold")), eq("tok-1")))
                .thenReturn(1L);
        when(redisTemplate.execute(any(RedisScript.class), eq(Collections.singletonList("flight:1:seat:1A:hold")), eq("wrong")))
                .thenReturn(0L);

        assertThat(seatHoldStore.releaseIfOwned(1L, "1A", "tok-1")).isTrue();
        assertThat(seatHoldStore.releaseIfOwned(1L, "1A", "wrong")).isFalse();
        assertThat(seatHoldStore.releaseIfOwned(1L, "1A", " ")).isFalse();
    }

    @Test
    @DisplayName("findHeldSeatNumbers() returns only seats with non-null Redis hold values")
    void shouldFindHeldSeatsUsingMultiGet() {
        List<String> seats = List.of("1A", "1B", "2A");
        List<String> keys = List.of("flight:1:seat:1A:hold", "flight:1:seat:1B:hold", "flight:1:seat:2A:hold");
        when(valueOperations.multiGet(keys)).thenReturn(Arrays.asList("tok-1", null, "tok-2"));

        Set<String> held = seatHoldStore.findHeldSeatNumbers(1L, seats);

        assertThat(held).containsExactlyInAnyOrder("1A", "2A");
        assertThat(seatHoldStore.findHeldSeatNumbers(1L, List.of())).isEmpty();
    }
}
