package com.cnpm.flightbooking.integration;

import com.cnpm.flightbooking.booking.dto.BookingRequest;
import com.cnpm.flightbooking.payment.CustomerType;
import com.cnpm.flightbooking.payment.PaymentMethod;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@TestPropertySource(properties = "app.seat-hold.ttl=PT2S")
class SeatHoldExpirationIT extends AbstractIntegrationTest {

    private Long flightId;

    @BeforeEach
    void setUp() {
        resetDatabaseAndRedis();
        flightId = seedFlight("VN-303", new BigDecimal("1500000.00"), List.of("1A"));
    }

    @Test
    @DisplayName("Expired holdToken is rejected (409) and another user can hold and book the seat")
    void shouldAutoReleaseSeatWhenRedisTtlExpires() throws Exception {
        MvcResult holdResult = mockMvc.perform(post("/api/v1/flights/{flightId}/seats/{seat}/hold", flightId, "1A"))
                .andExpect(status().isCreated())
                .andReturn();

        String expiredToken = jsonMapper.readTree(holdResult.getResponse().getContentAsString())
                .get("holdToken").asText();

        await().atMost(5, SECONDS)
                .pollInterval(Duration.ofMillis(200))
                .untilAsserted(() ->
                        mockMvc.perform(get("/api/v1/flights/{flightId}/seats", flightId))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$[0].status", is("AVAILABLE")))
                );

        BookingRequest expiredConfirm = BookingRequest.builder()
                .flightId(flightId)
                .seatNumber("1A")
                .customerName("Late User")
                .customerEmail("late@example.com")
                .customerPhone("0987654321")
                .customerType(CustomerType.STANDARD)
                .paymentMethod(PaymentMethod.VNPAY)
                .rewardPoints(0)
                .isHoliday(false)
                .holdToken(expiredToken)
                .build();

        mockMvc.perform(post("/api/v1/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(expiredConfirm)))
                .andExpect(status().isConflict());

        BookingRequest freshBooking = BookingRequest.builder()
                .flightId(flightId)
                .seatNumber("1A")
                .customerName("New User")
                .customerEmail("new@example.com")
                .customerPhone("0987654321")
                .customerType(CustomerType.STANDARD)
                .paymentMethod(PaymentMethod.VNPAY)
                .rewardPoints(0)
                .isHoliday(false)
                .build();

        mockMvc.perform(post("/api/v1/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(freshBooking)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status", is("CONFIRMED")));
    }
}
