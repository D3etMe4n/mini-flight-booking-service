package com.cnpm.flightbooking.booking.internal;

import com.cnpm.flightbooking.booking.dto.BookingRequest;
import com.cnpm.flightbooking.booking.dto.BookingResponse;
import com.cnpm.flightbooking.booking.event.BookingConfirmedEvent;
import com.cnpm.flightbooking.flight.FlightFacade;
import com.cnpm.flightbooking.flight.dto.FlightResponse;
import com.cnpm.flightbooking.flight.exception.SeatUnavailableException;
import com.cnpm.flightbooking.payment.CustomerType;
import com.cnpm.flightbooking.payment.PaymentFacade;
import com.cnpm.flightbooking.payment.PaymentMethod;
import com.cnpm.flightbooking.payment.dto.PaymentRequest;
import com.cnpm.flightbooking.payment.dto.PaymentResultResponse;
import com.cnpm.flightbooking.payment.exception.PaymentFailedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BookingTransactionOrchestratorTest {

    @Mock
    private FlightFacade flightFacade;

    @Mock
    private PaymentFacade paymentFacade;

    @Mock
    private BookingService bookingService;

    @Mock
    private IdempotencyService idempotencyService;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    @InjectMocks
    private BookingTransactionOrchestrator orchestrator;

    private BookingRequest validRequest;
    private Booking pendingBooking;
    private FlightResponse flightResponse;

    @BeforeEach
    void setUp() {
        validRequest = BookingRequest.builder()
                .flightId(101L)
                .seatNumber("12A")
                .customerName("John Doe")
                .customerEmail("john@example.com")
                .customerPhone("0987654321")
                .customerType(CustomerType.STANDARD)
                .paymentMethod(PaymentMethod.CREDIT_CARD)
                .rewardPoints(0)
                .isHoliday(false)
                .holdToken("hold-token-1")
                .build();

        pendingBooking = Booking.builder()
                .id(1L)
                .bookingCode("PNR-XYZ789")
                .flightId(101L)
                .customerEmail("john@example.com")
                .seatNumber("12A")
                .status(BookingStatus.PENDING)
                .build();

        flightResponse = new FlightResponse(101L, "VN123", 100, new BigDecimal("1500000"));
    }

    @Test
    @DisplayName("executeBooking() - Happy path saves idempotency record and publishes BookingConfirmedEvent")
    void shouldCompleteBookingSuccessfully() {
        when(flightFacade.reserveSeat(101L, "12A", "hold-token-1")).thenReturn(true);
        when(bookingService.initiateBooking(validRequest)).thenReturn(pendingBooking);
        when(flightFacade.getFlightById(101L)).thenReturn(flightResponse);
        when(paymentFacade.processPayment(any(PaymentRequest.class))).thenReturn(
                PaymentResultResponse.builder()
                        .isSuccess(true)
                        .amountPaid(new BigDecimal("1500000"))
                        .transactionRef("TXN-123")
                        .build()
        );

        BookingResponse response = orchestrator.executeBooking(validRequest, "idem-1", "hash-1");

        assertThat(response.status()).isEqualTo("CONFIRMED");
        assertThat(response.bookingCode()).isEqualTo("PNR-XYZ789");
        verify(bookingService).confirmBooking(1L, new BigDecimal("1500000"));
        verify(idempotencyService).saveCompleted("idem-1", "hash-1", response);
        verify(eventPublisher).publishEvent(any(BookingConfirmedEvent.class));
        verify(flightFacade, never()).releaseSeat(anyLong(), anyString());
    }

    @Test
    @DisplayName("executeBooking() - Should throw SeatUnavailableException when seat cannot be reserved")
    void shouldThrowWhenSeatCannotBeReserved() {
        when(flightFacade.reserveSeat(101L, "12A", "hold-token-1")).thenReturn(false);

        assertThatThrownBy(() -> orchestrator.executeBooking(validRequest, "idem-1", "hash-1"))
                .isInstanceOf(SeatUnavailableException.class);

        verifyNoInteractions(bookingService, paymentFacade, idempotencyService, eventPublisher);
    }

    @Test
    @DisplayName("executeBooking() - Payment failed triggers compensation without saving idempotency or event")
    void shouldCompensateWhenPaymentFails() {
        when(flightFacade.reserveSeat(101L, "12A", "hold-token-1")).thenReturn(true);
        when(bookingService.initiateBooking(validRequest)).thenReturn(pendingBooking);
        when(flightFacade.getFlightById(101L)).thenReturn(flightResponse);
        when(paymentFacade.processPayment(any(PaymentRequest.class))).thenReturn(
                PaymentResultResponse.builder()
                        .isSuccess(false)
                        .failureReason("Insufficient balance")
                        .build()
        );

        assertThatThrownBy(() -> orchestrator.executeBooking(validRequest, "idem-1", "hash-1"))
                .isInstanceOf(PaymentFailedException.class)
                .hasMessageContaining("Insufficient balance");

        verify(bookingService).cancelBookingBySystem(1L, "Payment failed");
        verify(flightFacade).releaseSeat(101L, "12A");
        verifyNoInteractions(idempotencyService, eventPublisher);
    }
}
