package com.cnpm.flightbooking.booking.internal;

import com.cnpm.flightbooking.booking.BookingFacade;
import com.cnpm.flightbooking.booking.dto.*;
import com.cnpm.flightbooking.booking.event.BookingCancelledEvent;
import com.cnpm.flightbooking.flight.FlightFacade;
import com.cnpm.flightbooking.payment.PaymentFacade;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
class BookingFacadeImpl implements BookingFacade {

    private final BookingTransactionOrchestrator transactionOrchestrator;
    private final BookingService bookingService;
    private final IdempotencyService idempotencyService;
    private final FlightFacade flightFacade;
    private final PaymentFacade paymentFacade;
    private final ApplicationEventPublisher eventPublisher;

    @Override
    public BookingExecutionResult bookFlight(BookingRequest request, String idempotencyKey) {
        String normalizedKey = (idempotencyKey == null || idempotencyKey.isBlank())
                ? null
                : idempotencyKey.trim();

        if (normalizedKey == null) {
            BookingResponse response = transactionOrchestrator.executeBooking(request, null, null);
            return new BookingExecutionResult(response, false);
        }

        String requestHash = idempotencyService.computeRequestHash(request);

        Optional<BookingResponse> existing = idempotencyService.findExistingResponse(normalizedKey, requestHash);
        if (existing.isPresent()) {
            return new BookingExecutionResult(existing.get(), true);
        }

        String lockToken = idempotencyService.acquireInFlightLock(normalizedKey);
        try {
            Optional<BookingResponse> doubleChecked = idempotencyService.findExistingResponse(normalizedKey, requestHash);
            if (doubleChecked.isPresent()) {
                return new BookingExecutionResult(doubleChecked.get(), true);
            }

            BookingResponse response = transactionOrchestrator.executeBooking(request, normalizedKey, requestHash);
            return new BookingExecutionResult(response, false);
        } catch (DataIntegrityViolationException ex) {
            Optional<BookingResponse> replayed = idempotencyService.findExistingResponse(normalizedKey, requestHash);
            if (replayed.isPresent()) {
                return new BookingExecutionResult(replayed.get(), true);
            }
            throw ex;
        } finally {
            idempotencyService.releaseInFlightLock(normalizedKey, lockToken);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public BookingDetailResponse getBookingByCode(String bookingCode) {
        return bookingService.getBookingByCode(bookingCode);
    }

    @Override
    @Transactional(readOnly = true)
    public List<BookingSummaryResponse> getBookingsByCustomerEmail(String email) {
        return bookingService.getBookingsByEmail(email);
    }

    @Override
    @Transactional
    public void cancelBookingByCustomer(Long bookingId, String reason) {
        log.info("Processing customer cancellation for booking ID: {}, Reason: {}", bookingId, reason);

        Booking cancelledBooking = bookingService.cancelBookingByCustomer(bookingId, reason);

        flightFacade.releaseSeat(cancelledBooking.getFlightId(), cancelledBooking.getSeatNumber());
        log.info("Released seat {} for flight ID {}", cancelledBooking.getSeatNumber(), cancelledBooking.getFlightId());

        paymentFacade.refundPayment(cancelledBooking.getId());

        BigDecimal refundAmount = cancelledBooking.getTotalAmount();
        BookingCancelledEvent event = new BookingCancelledEvent(
                cancelledBooking.getId(),
                cancelledBooking.getBookingCode(),
                cancelledBooking.getCustomerEmail(),
                cancelledBooking.getFlightId(),
                cancelledBooking.getSeatNumber(),
                refundAmount,
                reason
        );
        eventPublisher.publishEvent(event);

        log.info("Booking cancellation completed successfully for booking code: {}", cancelledBooking.getBookingCode());
    }
}
