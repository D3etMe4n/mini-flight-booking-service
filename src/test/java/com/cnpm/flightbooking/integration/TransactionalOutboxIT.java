package com.cnpm.flightbooking.integration;

import com.cnpm.flightbooking.booking.dto.BookingRequest;
import com.cnpm.flightbooking.notification.internal.NotificationSender;
import com.cnpm.flightbooking.payment.CustomerType;
import com.cnpm.flightbooking.payment.PaymentMethod;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class TransactionalOutboxIT extends AbstractIntegrationTest {

    @Autowired
    private IncompleteEventPublications incompleteEventPublications;

    @MockitoSpyBean
    private NotificationSender notificationSender;

    private Long flightId;

    @BeforeEach
    void setUp() {
        reset(notificationSender);
        resetDatabaseAndRedis();
        flightId = seedFlight("VN-505", new BigDecimal("1500000.00"), List.of("1A", "1B"));
    }

    @Test
    @DisplayName("Happy path: BookingConfirmedEvent is persisted in outbox and marked COMPLETED after delivery")
    void shouldCompleteOutboxPublicationOnSuccessfulNotification() throws Exception {
        BookingRequest request = buildRequest(flightId, "1A");

        mockMvc.perform(post("/api/v1/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(request)))
                .andExpect(status().isCreated());

        await().atMost(5, SECONDS)
                .pollInterval(Duration.ofMillis(150))
                .untilAsserted(() -> {
                    Integer completedEvents = jdbcTemplate.queryForObject(
                            "SELECT count(*) FROM event_publication WHERE completion_date IS NOT NULL",
                            Integer.class
                    );
                    Integer sentLogs = jdbcTemplate.queryForObject(
                            "SELECT count(*) FROM notification_logs WHERE status = 'SENT'",
                            Integer.class
                    );
                    assertThat(completedEvents).isEqualTo(1);
                    assertThat(sentLogs).isEqualTo(1);
                });
    }

    @Test
    @DisplayName("Outbox retry: transient notification failure leaves event incomplete, resubmission completes it")
    void shouldKeepFailedPublicationIncompleteAndRecoverOnResubmission() throws Exception {
        doThrow(new RuntimeException("Simulated SMTP outage"))
                .doCallRealMethod()
                .when(notificationSender).sendEmail(anyString(), anyString(), anyString());

        BookingRequest request = buildRequest(flightId, "1A");

        mockMvc.perform(post("/api/v1/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(request)))
                .andExpect(status().isCreated());

        await().atMost(5, SECONDS)
                .pollInterval(Duration.ofMillis(150))
                .untilAsserted(() -> {
                    Integer failedLogs = jdbcTemplate.queryForObject(
                            "SELECT count(*) FROM notification_logs WHERE status = 'FAILED'",
                            Integer.class
                    );
                    Integer incompleteCount = jdbcTemplate.queryForObject(
                            "SELECT count(*) FROM event_publication WHERE completion_date IS NULL",
                            Integer.class
                    );
                    assertThat(failedLogs).isEqualTo(1);
                    assertThat(incompleteCount).isEqualTo(1);
                });

        incompleteEventPublications.resubmitIncompletePublications(publication -> true);

        await().atMost(5, SECONDS)
                .pollInterval(Duration.ofMillis(150))
                .untilAsserted(() -> {
                    Integer completedEvents = jdbcTemplate.queryForObject(
                            "SELECT count(*) FROM event_publication WHERE completion_date IS NOT NULL",
                            Integer.class
                    );
                    Integer sentLogs = jdbcTemplate.queryForObject(
                            "SELECT count(*) FROM notification_logs WHERE status = 'SENT'",
                            Integer.class
                    );
                    assertThat(completedEvents).isEqualTo(1);
                    assertThat(sentLogs).isEqualTo(1);
                });
    }

    @Test
    @DisplayName("Atomicity: failed payment must NOT publish any event into event_publication")
    void shouldNotPublishOutboxEventWhenPaymentFails() throws Exception {
        Long expensiveFlightId = seedFlight("VN-888", new BigDecimal("150000000.00"), List.of("1A"));
        BookingRequest request = buildRequest(expensiveFlightId, "1A");

        mockMvc.perform(post("/api/v1/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest());

        Integer outboxCount = jdbcTemplate.queryForObject("SELECT count(*) FROM event_publication", Integer.class);
        assertThat(outboxCount).isZero();
    }

    private BookingRequest buildRequest(Long targetFlightId, String seatNumber) {
        return BookingRequest.builder()
                .flightId(targetFlightId)
                .seatNumber(seatNumber)
                .customerName("Outbox Tester")
                .customerEmail("outbox@example.com")
                .customerPhone("0987654321")
                .customerType(CustomerType.STANDARD)
                .paymentMethod(PaymentMethod.VNPAY)
                .rewardPoints(0)
                .isHoliday(false)
                .build();
    }
}
