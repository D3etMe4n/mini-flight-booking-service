package com.cnpm.flightbooking.notification.internal;

import com.cnpm.flightbooking.booking.event.BookingCancelledEvent;
import com.cnpm.flightbooking.booking.event.BookingConfirmedEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BookingEventListenerTest {

    @Mock
    private NotificationSender notificationSender;

    @Mock
    private NotificationLogRepository notificationLogRepository;

    @Mock
    private NotificationLogRecorder notificationLogRecorder;

    @InjectMocks
    private BookingEventListener listener;

    @Test
    @DisplayName("handleBookingConfirmed() sends email and saves SENT audit log")
    void shouldHandleBookingConfirmedSuccessfully() {
        BookingConfirmedEvent event = new BookingConfirmedEvent(
                1L, "PNR-123456", "john@example.com", "VN-123", "1A", new BigDecimal("1500000")
        );

        listener.handleBookingConfirmed(event);

        verify(notificationSender).sendEmail(eq("john@example.com"), contains("VN-123"), contains("PNR-123456"));
        ArgumentCaptor<NotificationLog> captor = ArgumentCaptor.forClass(NotificationLog.class);
        verify(notificationLogRepository).save(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(NotificationStatus.SENT);
        verifyNoInteractions(notificationLogRecorder);
    }

    @Test
    @DisplayName("handleBookingCancelled() sends email and saves SENT audit log")
    void shouldHandleBookingCancelledSuccessfully() {
        BookingCancelledEvent event = new BookingCancelledEvent(
                1L, "PNR-123456", "john@example.com", 10L, "1A", new BigDecimal("1500000"), "Schedule change"
        );

        listener.handleBookingCancelled(event);

        verify(notificationSender).sendEmail(eq("john@example.com"), contains("PNR-123456"), contains("Schedule change"));
        ArgumentCaptor<NotificationLog> captor = ArgumentCaptor.forClass(NotificationLog.class);
        verify(notificationLogRepository).save(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(NotificationStatus.SENT);
    }

    @Test
    @DisplayName("Rethrows exception and records FAILED log in REQUIRES_NEW recorder when delivery fails")
    void shouldRecordFailureAndRethrowWhenDeliveryFails() {
        BookingConfirmedEvent event = new BookingConfirmedEvent(
                1L, "PNR-123456", "john@example.com", "VN-123", "1A", new BigDecimal("1500000")
        );
        doThrow(new RuntimeException("SMTP unavailable"))
                .when(notificationSender).sendEmail(anyString(), anyString(), anyString());

        assertThatThrownBy(() -> listener.handleBookingConfirmed(event))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("SMTP unavailable");

        verify(notificationLogRecorder).recordFailure(
                eq(1L),
                eq("john@example.com"),
                eq(NotificationChannel.EMAIL),
                anyString(),
                anyString(),
                eq("SMTP unavailable")
        );
        verifyNoInteractions(notificationLogRepository);
    }
}
