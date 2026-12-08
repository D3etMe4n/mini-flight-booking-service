package com.cnpm.flightbooking.integration;

import com.cnpm.flightbooking.booking.dto.BookingRequest;
import com.cnpm.flightbooking.payment.CustomerType;
import com.cnpm.flightbooking.payment.PaymentMethod;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SeatHoldAndConcurrencyIT extends AbstractIntegrationTest {

    private Long flightId;

    @BeforeEach
    void setUp() {
        resetDatabaseAndRedis();
        flightId = seedFlight("VN-202", new BigDecimal("1500000.00"), List.of("1A", "1B", "2A", "2B", "3A", "3B"));
    }

    @Test
    @DisplayName("Hold -> seat map HELD -> 2nd user blocked (409) -> confirm with holdToken -> Redis hold cleaned")
    void shouldHoldSeatBlockOthersAndConfirmWithToken() throws Exception {
        MvcResult holdResult = mockMvc.perform(post("/api/v1/flights/{flightId}/seats/{seat}/hold", flightId, "1A"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.seatNumber", is("1A")))
                .andExpect(jsonPath("$.holdToken").isNotEmpty())
                .andReturn();

        String holdToken = jsonMapper.readTree(holdResult.getResponse().getContentAsString())
                .get("holdToken").asText();

        mockMvc.perform(get("/api/v1/flights/{flightId}/seats", flightId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].seatNumber", is("1A")))
                .andExpect(jsonPath("$[0].status", is("HELD")));

        mockMvc.perform(post("/api/v1/flights/{flightId}/seats/{seat}/hold", flightId, "1A"))
                .andExpect(status().isConflict());

        // Lua safe unlock: wrong token cannot evict the real owner's hold
        mockMvc.perform(delete("/api/v1/flights/{flightId}/seats/{seat}/hold", flightId, "1A")
                        .header("X-Hold-Token", "forged-token"))
                .andExpect(status().isConflict());
        assertThat(redisTemplate.hasKey("flight:" + flightId + ":seat:1A:hold")).isTrue();

        BookingRequest confirmRequest = buildBookingRequest("1A", "owner@example.com", holdToken);
        mockMvc.perform(post("/api/v1/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(confirmRequest)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status", is("CONFIRMED")));

        assertThat(redisTemplate.hasKey("flight:" + flightId + ":seat:1A:hold")).isFalse();

        mockMvc.perform(get("/api/v1/flights/{flightId}/seats", flightId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].seatNumber", is("1A")))
                .andExpect(jsonPath("$[0].status", is("RESERVED")));
    }

    @Test
    @DisplayName("Same-seat concurrency race: 10 threads book seat 1A -> exactly 1 succeeds, 9 return 409")
    void shouldPreventDoubleBookingUnderSameSeatConcurrency() throws Exception {
        int threads = 10;
        List<Integer> statuses = runConcurrentBookings(threads, i -> buildBookingRequest("1A", "user" + i + "@example.com", null));

        long createdCount = statuses.stream().filter(s -> s == 201).count();
        long conflictCount = statuses.stream().filter(s -> s == 409).count();

        assertThat(createdCount).isEqualTo(1);
        assertThat(conflictCount).isEqualTo(threads - 1);

        Integer bookingsCount = jdbcTemplate.queryForObject("SELECT count(*) FROM bookings WHERE status = 'CONFIRMED'", Integer.class);
        Integer paymentsCount = jdbcTemplate.queryForObject("SELECT count(*) FROM payment_transactions WHERE status = 'SUCCESS'", Integer.class);
        Integer availableSeats = jdbcTemplate.queryForObject("SELECT available_seats FROM flights WHERE id = ?", Integer.class, flightId);

        assertThat(bookingsCount).isEqualTo(1);
        assertThat(paymentsCount).isEqualTo(1);
        assertThat(availableSeats).isEqualTo(5);
    }

    @Test
    @DisplayName("Different-seat concurrency race: 6 threads book 6 distinct seats -> all 6 succeed without false contention")
    void shouldAllowConcurrentBookingsForDifferentSeats() throws Exception {
        List<String> seats = List.of("1A", "1B", "2A", "2B", "3A", "3B");
        List<Integer> statuses = runConcurrentBookings(seats.size(), i ->
                buildBookingRequest(seats.get(i), "pax" + i + "@example.com", null));

        assertThat(statuses).containsOnly(201);

        Integer bookingsCount = jdbcTemplate.queryForObject("SELECT count(*) FROM bookings WHERE status = 'CONFIRMED'", Integer.class);
        Integer availableSeats = jdbcTemplate.queryForObject("SELECT available_seats FROM flights WHERE id = ?", Integer.class, flightId);

        assertThat(bookingsCount).isEqualTo(6);
        assertThat(availableSeats).isZero();
    }

    private List<Integer> runConcurrentBookings(int threadCount, java.util.function.IntFunction<BookingRequest> requestFactory)
            throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch readyLatch = new CountDownLatch(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();

        for (int i = 0; i < threadCount; i++) {
            final int idx = i;
            futures.add(executor.submit(() -> {
                BookingRequest req = requestFactory.apply(idx);
                String payload = jsonMapper.writeValueAsString(req);
                readyLatch.countDown();
                startLatch.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(post("/api/v1/bookings")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(payload))
                        .andReturn()
                        .getResponse()
                        .getStatus();
            }));
        }

        assertThat(readyLatch.await(5, TimeUnit.SECONDS)).isTrue();
        startLatch.countDown();

        List<Integer> statuses = new ArrayList<>();
        for (Future<Integer> future : futures) {
            statuses.add(future.get(15, TimeUnit.SECONDS));
        }
        executor.shutdown();
        return statuses;
    }

    private BookingRequest buildBookingRequest(String seatNumber, String email, String holdToken) {
        return BookingRequest.builder()
                .flightId(flightId)
                .seatNumber(seatNumber)
                .customerName("Concurrent Passenger")
                .customerEmail(email)
                .customerPhone("0987654321")
                .customerType(CustomerType.STANDARD)
                .paymentMethod(PaymentMethod.VNPAY)
                .rewardPoints(0)
                .isHoliday(false)
                .holdToken(holdToken)
                .build();
    }
}
