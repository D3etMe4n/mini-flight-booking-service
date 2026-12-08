package com.cnpm.flightbooking.notification.internal;

import com.cnpm.flightbooking.booking.event.BookingCancelledEvent;
import com.cnpm.flightbooking.booking.event.BookingConfirmedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class BookingEventListener {

    private final NotificationSender notificationSender;
    private final NotificationLogRepository notificationLogRepository;
    private final NotificationLogRecorder notificationLogRecorder;

    @ApplicationModuleListener
    public void handleBookingConfirmed(BookingConfirmedEvent event) {
        log.info("Processing BookingConfirmedEvent for bookingCode={} (bookingId={})",
                event.bookingCode(), event.bookingId());

        String title = "Booking Confirmation - Flight " + event.flightNumber();
        String content = String.format(
                "Dear Customer, your booking %s (#%d) for flight %s (Seat %s) has been confirmed. Total paid: %s VND.",
                event.bookingCode(),
                event.bookingId(),
                event.flightNumber(),
                event.seatNumber(),
                event.totalAmount()
        );

        dispatchAndRecord(event.bookingId(), event.customerEmail(), title, content);
    }

    @ApplicationModuleListener
    public void handleBookingCancelled(BookingCancelledEvent event) {
        log.info("Processing BookingCancelledEvent for bookingCode={} (bookingId={})",
                event.bookingCode(), event.bookingId());

        String title = "Booking Cancellation Notice - " + event.bookingCode();
        String content = String.format(
                "Dear Customer, your booking %s (Seat %s) has been cancelled. Refund amount: %s VND. Reason: %s",
                event.bookingCode(),
                event.seatNumber(),
                event.refundedAmount(),
                event.reason()
        );

        dispatchAndRecord(event.bookingId(), event.customerEmail(), title, content);
    }

    private void dispatchAndRecord(Long bookingId, String recipient, String title, String content) {
        try {
            notificationSender.sendEmail(recipient, title, content);
            saveSentLog(bookingId, recipient, title, content);
        } catch (RuntimeException ex) {
            log.error("Failed to send notification for bookingId={} to {}: {}",
                    bookingId, recipient, ex.getMessage());
            notificationLogRecorder.recordFailure(
                    bookingId,
                    recipient,
                    NotificationChannel.EMAIL,
                    title,
                    content,
                    ex.getMessage()
            );
            throw ex;
        }
    }

    private void saveSentLog(Long bookingId, String recipient, String title, String content) {
        NotificationLog notificationLog = NotificationLog.builder()
                .bookingId(bookingId)
                .recipient(recipient)
                .channel(NotificationChannel.EMAIL)
                .title(title)
                .content(content)
                .status(NotificationStatus.SENT)
                .build();
        notificationLogRepository.save(notificationLog);
    }
}
