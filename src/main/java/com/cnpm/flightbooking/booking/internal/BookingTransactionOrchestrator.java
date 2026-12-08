package com.cnpm.flightbooking.booking.internal;

import com.cnpm.flightbooking.booking.dto.BookingRequest;
import com.cnpm.flightbooking.booking.dto.BookingResponse;
import com.cnpm.flightbooking.booking.event.BookingConfirmedEvent;
import com.cnpm.flightbooking.flight.FlightFacade;
import com.cnpm.flightbooking.flight.dto.FlightResponse;
import com.cnpm.flightbooking.flight.exception.SeatUnavailableException;
import com.cnpm.flightbooking.payment.PaymentFacade;
import com.cnpm.flightbooking.payment.dto.PaymentRequest;
import com.cnpm.flightbooking.payment.dto.PaymentResultResponse;
import com.cnpm.flightbooking.payment.exception.PaymentFailedException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

@Slf4j
@Service
@RequiredArgsConstructor
class BookingTransactionOrchestrator {

    private final FlightFacade flightFacade;
    private final PaymentFacade paymentFacade;
    private final BookingService bookingService;
    private final IdempotencyService idempotencyService;
    private final ApplicationEventPublisher eventPublisher;

    @Transactional(noRollbackFor = PaymentFailedException.class)
    public BookingResponse executeBooking(BookingRequest request,
                                          String idempotencyKey,
                                          String requestHash) {
        Long flightId = request.flightId();
        String seatNumber = request.seatNumber();

        boolean seatReserved = flightFacade.reserveSeat(flightId, seatNumber, request.holdToken());
        if (!seatReserved) {
            throw new SeatUnavailableException(seatNumber, flightId);
        }

        Booking booking = bookingService.initiateBooking(request);

        FlightResponse flight = flightFacade.getFlightById(flightId);
        PaymentRequest paymentRequest = PaymentRequest.builder()
                .bookingId(booking.getId())
                .basePrice(flight.basePrice())
                .customerType(request.customerType())
                .paymentMethod(request.paymentMethod())
                .rewardPoints(request.rewardPoints())
                .isHoliday(request.isHoliday())
                .build();

        PaymentResultResponse paymentResult = paymentFacade.processPayment(paymentRequest);

        if (!paymentResult.isSuccess()) {
            log.warn("Payment failed for booking code: {}. Reason: {}",
                    booking.getBookingCode(), paymentResult.failureReason());

            bookingService.cancelBookingBySystem(booking.getId(), "Payment failed");
            flightFacade.releaseSeat(flightId, seatNumber);

            throw new PaymentFailedException(paymentResult.failureReason());
        }

        BigDecimal chargedAmount = paymentResult.amountPaid();
        bookingService.confirmBooking(booking.getId(), chargedAmount);

        BookingResponse response = BookingResponse.builder()
                .bookingCode(booking.getBookingCode())
                .status(BookingStatus.CONFIRMED.name())
                .chargedAmount(chargedAmount)
                .message("Booking and payment processed successfully.")
                .build();

        if (idempotencyKey != null) {
            idempotencyService.saveCompleted(idempotencyKey, requestHash, response);
        }

        BookingConfirmedEvent confirmedEvent = new BookingConfirmedEvent(
                booking.getId(),
                booking.getBookingCode(),
                booking.getCustomerEmail(),
                flight.flightNumber(),
                seatNumber,
                chargedAmount
        );
        eventPublisher.publishEvent(confirmedEvent);

        return response;
    }
}
