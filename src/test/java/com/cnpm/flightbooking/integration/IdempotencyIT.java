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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class IdempotencyIT extends AbstractIntegrationTest {

    private Long flightId;

    @BeforeEach
    void setUp() {
        resetDatabaseAndRedis();
        flightId = seedFlight("VN-404", new BigDecimal("1500000.00"), List.of("1A", "1B"));
    }

    @Test
    @DisplayName("Sequential retry with same Idempotency-Key replays original booking without duplicate charge")
    void shouldReplayOriginalBookingOnSequentialRetry() throws Exception {
        BookingRequest request = buildRequest("1A");
        String payload = jsonMapper.writeValueAsString(request);
        String key = "idem-seq-001";

        MvcResult first = mockMvc.perform(post("/api/v1/bookings")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist("Idempotency-Replayed"))
                .andReturn();

        String bookingCode = jsonMapper.readTree(first.getResponse().getContentAsString())
                .get("bookingCode").asText();

        mockMvc.perform(post("/api/v1/bookings")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.bookingCode", is(bookingCode)));

        Integer bookingsCount = jdbcTemplate.queryForObject("SELECT count(*) FROM bookings", Integer.class);
        Integer paymentsCount = jdbcTemplate.queryForObject("SELECT count(*) FROM payment_transactions", Integer.class);
        assertThat(bookingsCount).isEqualTo(1);
        assertThat(paymentsCount).isEqualTo(1);
    }

    @Test
    @DisplayName("Reusing Idempotency-Key with different payload returns 409 Conflict")
    void shouldRejectIdempotencyKeyWithDifferentPayload() throws Exception {
        String key = "idem-mismatch-001";

        mockMvc.perform(post("/api/v1/bookings")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(buildRequest("1A"))))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/bookings")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(buildRequest("1B"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status", is(409)));
    }

    @Test
    @DisplayName("Concurrent duplicate requests with same Idempotency-Key create only 1 booking")
    void shouldCreateSingleBookingOnConcurrentDoubleClick() throws Exception {
        int threads = 5;
        String key = "idem-concurrent-001";
        String payload = jsonMapper.writeValueAsString(buildRequest("1A"));

        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch readyLatch = new CountDownLatch(threads);
        CountDownLatch startLatch = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            futures.add(executor.submit(() -> {
                readyLatch.countDown();
                startLatch.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(post("/api/v1/bookings")
                                .header("Idempotency-Key", key)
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

        assertThat(statuses.stream().filter(s -> s == 201).count()).isEqualTo(1);
        assertThat(statuses).allMatch(s -> s == 201 || s == 200 || s == 409);

        Integer bookingsCount = jdbcTemplate.queryForObject("SELECT count(*) FROM bookings", Integer.class);
        Integer paymentsCount = jdbcTemplate.queryForObject("SELECT count(*) FROM payment_transactions", Integer.class);
        assertThat(bookingsCount).isEqualTo(1);
        assertThat(paymentsCount).isEqualTo(1);
    }

    private BookingRequest buildRequest(String seatNumber) {
        return BookingRequest.builder()
                .flightId(flightId)
                .seatNumber(seatNumber)
                .customerName("Idempotent User")
                .customerEmail("idem@example.com")
                .customerPhone("0987654321")
                .customerType(CustomerType.STANDARD)
                .paymentMethod(PaymentMethod.MOMO)
                .rewardPoints(0)
                .isHoliday(false)
                .build();
    }
}
