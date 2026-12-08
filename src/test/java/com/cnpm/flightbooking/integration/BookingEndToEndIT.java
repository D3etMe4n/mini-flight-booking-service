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
import java.util.List;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class BookingEndToEndIT extends AbstractIntegrationTest {

    private Long flightId;

    @BeforeEach
    void setUp() {
        resetDatabaseAndRedis();
        flightId = seedFlight("VN-101", new BigDecimal("1500000.00"), List.of("1A", "1B"));
    }

    @Test
    @DisplayName("Full lifecycle: book -> query by code & email -> cancel -> refund & release seat")
    void shouldCompleteFullBookingAndCancellationLifecycle() throws Exception {
        BookingRequest request = BookingRequest.builder()
                .flightId(flightId)
                .seatNumber("1A")
                .customerName("John Doe")
                .customerEmail("johndoe@example.com")
                .customerPhone("0987654321")
                .customerType(CustomerType.VIP)
                .paymentMethod(PaymentMethod.VNPAY)
                .rewardPoints(500)
                .isHoliday(false)
                .build();

        MvcResult createResult = mockMvc.perform(post("/api/v1/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.bookingCode", startsWith("PNR-")))
                .andExpect(jsonPath("$.status", is("CONFIRMED")))
                .andExpect(jsonPath("$.chargedAmount", is(1200000.0)))
                .andReturn();

        String bookingCode = jsonMapper.readTree(createResult.getResponse().getContentAsString())
                .get("bookingCode").asText();

        mockMvc.perform(get("/api/v1/bookings/{bookingCode}", bookingCode))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bookingCode", is(bookingCode)))
                .andExpect(jsonPath("$.customerEmail", is("johndoe@example.com")))
                .andExpect(jsonPath("$.status", is("CONFIRMED")));

        mockMvc.perform(get("/api/v1/bookings").param("email", "johndoe@example.com"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].bookingCode", is(bookingCode)));

        Long bookingId = jdbcTemplate.queryForObject(
                "SELECT id FROM bookings WHERE booking_code = ?",
                Long.class,
                bookingCode
        );

        mockMvc.perform(post("/api/v1/bookings/{bookingId}/cancel", bookingId)
                        .param("reason", "Customer schedule changed"))
                .andExpect(status().isNoContent());

        String bookingStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM bookings WHERE id = ?",
                String.class,
                bookingId
        );
        String paymentStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM payment_transactions WHERE booking_id = ?",
                String.class,
                bookingId
        );
        Boolean seatReserved = jdbcTemplate.queryForObject(
                "SELECT is_reserved FROM flight_seats WHERE flight_id = ? AND seat_number = '1A'",
                Boolean.class,
                flightId
        );
        Integer availableSeats = jdbcTemplate.queryForObject(
                "SELECT available_seats FROM flights WHERE id = ?",
                Integer.class,
                flightId
        );

        assertThat(bookingStatus).isEqualTo("CANCELLED");
        assertThat(paymentStatus).isEqualTo("REFUNDED");
        assertThat(seatReserved).isFalse();
        assertThat(availableSeats).isEqualTo(2);

        await().atMost(5, SECONDS).untilAsserted(() -> {
            Integer sentCount = jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM notification_logs WHERE booking_id = ? AND status = 'SENT'",
                    Integer.class,
                    bookingId
            );
            assertThat(sentCount).isEqualTo(2);
        });
    }

    @Test
    @DisplayName("Payment failure triggers compensation: booking CANCELLED, payment FAILED, seat released")
    void shouldCompensateWhenPaymentExceedsLimit() throws Exception {
        Long expensiveFlightId = seedFlight("VN-999", new BigDecimal("120000000.00"), List.of("1A"));

        BookingRequest request = BookingRequest.builder()
                .flightId(expensiveFlightId)
                .seatNumber("1A")
                .customerName("Rich Traveler")
                .customerEmail("rich@example.com")
                .customerPhone("0912345678")
                .customerType(CustomerType.STANDARD)
                .paymentMethod(PaymentMethod.CREDIT_CARD)
                .rewardPoints(0)
                .isHoliday(false)
                .build();

        mockMvc.perform(post("/api/v1/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status", is(400)))
                .andExpect(jsonPath("$.message", containsString("Payment limit exceeded")));

        String bookingStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM bookings WHERE flight_id = ?",
                String.class,
                expensiveFlightId
        );
        String paymentStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM payment_transactions LIMIT 1",
                String.class
        );
        Boolean seatReserved = jdbcTemplate.queryForObject(
                "SELECT is_reserved FROM flight_seats WHERE flight_id = ? AND seat_number = '1A'",
                Boolean.class,
                expensiveFlightId
        );
        Integer availableSeats = jdbcTemplate.queryForObject(
                "SELECT available_seats FROM flights WHERE id = ?",
                Integer.class,
                expensiveFlightId
        );

        assertThat(bookingStatus).isEqualTo("CANCELLED");
        assertThat(paymentStatus).isEqualTo("FAILED");
        assertThat(seatReserved).isFalse();
        assertThat(availableSeats).isEqualTo(1);
    }

    @Test
    @DisplayName("Invalid payload returns unified 400 ErrorResponse with validation details")
    void shouldReturnUnifiedValidationError() throws Exception {
        BookingRequest invalidRequest = BookingRequest.builder()
                .flightId(flightId)
                .seatNumber("0Z")
                .customerName("Invalid User")
                .customerEmail("not-an-email")
                .customerPhone("123")
                .customerType(CustomerType.STANDARD)
                .paymentMethod(PaymentMethod.VNPAY)
                .rewardPoints(-1)
                .isHoliday(false)
                .build();

        mockMvc.perform(post("/api/v1/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(invalidRequest)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status", is(400)))
                .andExpect(jsonPath("$.message", is("Input validation failed")))
                .andExpect(jsonPath("$.details.seatNumber").exists())
                .andExpect(jsonPath("$.details.customerEmail").exists())
                .andExpect(jsonPath("$.details.customerPhone").exists())
                .andExpect(jsonPath("$.details.rewardPoints").exists());
    }
}
