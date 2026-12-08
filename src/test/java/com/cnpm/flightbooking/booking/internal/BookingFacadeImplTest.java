package com.cnpm.flightbooking.booking.internal;

import com.cnpm.flightbooking.booking.dto.BookingExecutionResult;
import com.cnpm.flightbooking.booking.dto.BookingRequest;
import com.cnpm.flightbooking.booking.dto.BookingResponse;
import com.cnpm.flightbooking.booking.event.BookingCancelledEvent;
import com.cnpm.flightbooking.flight.FlightFacade;
import com.cnpm.flightbooking.payment.CustomerType;
import com.cnpm.flightbooking.payment.PaymentFacade;
import com.cnpm.flightbooking.payment.PaymentMethod;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BookingFacadeImplTest {

    @Mock
    private BookingTransactionOrchestrator transactionOrchestrator;

    @Mock
    private BookingService bookingService;

    @Mock
    private IdempotencyService idempotencyService;

    @Mock
    private FlightFacade flightFacade;

    @Mock
    private PaymentFacade paymentFacade;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    @InjectMocks
    private BookingFacadeImpl bookingFacade;

    private BookingRequest validRequest;
    private BookingResponse sampleResponse;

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
                .build();

        sampleResponse = BookingResponse.builder()
                .bookingCode("PNR-XYZ789")
                .status("CONFIRMED")
                .chargedAmount(new BigDecimal("1500000"))
                .message("Booking and payment processed successfully.")
                .build();
    }

    @Test
    @DisplayName("bookFlight() without Idempotency-Key - Should delegate directly")
    void shouldBookDirectlyWithoutIdempotencyKey() {
        when(transactionOrchestrator.executeBooking(validRequest, null, null)).thenReturn(sampleResponse);

        BookingExecutionResult result = bookingFacade.bookFlight(validRequest, "   ");

        assertThat(result.replayed()).isFalse();
        assertThat(result.response()).isEqualTo(sampleResponse);
        verifyNoInteractions(idempotencyService);
    }

    @Test
    @DisplayName("bookFlight() with Idempotency-Key - Should replay existing response without locking")
    void shouldReplayExistingIdempotentResponse() {
        when(idempotencyService.computeRequestHash(validRequest)).thenReturn("hash-1");
        when(idempotencyService.findExistingResponse("key-1", "hash-1")).thenReturn(Optional.of(sampleResponse));

        BookingExecutionResult result = bookingFacade.bookFlight(validRequest, " key-1 ");

        assertThat(result.replayed()).isTrue();
        assertThat(result.response()).isEqualTo(sampleResponse);
        verify(idempotencyService, never()).acquireInFlightLock(any());
        verifyNoInteractions(transactionOrchestrator);
    }

    @Test
    @DisplayName("bookFlight() with fresh Idempotency-Key - Should acquire lock, execute, and release lock")
    void shouldExecuteAndReleaseLockForNewIdempotencyKey() {
        when(idempotencyService.computeRequestHash(validRequest)).thenReturn("hash-1");
        when(idempotencyService.findExistingResponse("key-1", "hash-1")).thenReturn(Optional.empty());
        when(idempotencyService.acquireInFlightLock("key-1")).thenReturn("lock-token");
        when(transactionOrchestrator.executeBooking(validRequest, "key-1", "hash-1")).thenReturn(sampleResponse);

        BookingExecutionResult result = bookingFacade.bookFlight(validRequest, "key-1");

        assertThat(result.replayed()).isFalse();
        assertThat(result.response()).isEqualTo(sampleResponse);
        verify(idempotencyService).releaseInFlightLock("key-1", "lock-token");
    }

    @Test
    @DisplayName("bookFlight() with Idempotency-Key race - Should replay on DataIntegrityViolationException")
    void shouldReplayWhenConcurrentInsertHitsUniqueConstraint() {
        when(idempotencyService.computeRequestHash(validRequest)).thenReturn("hash-1");
        when(idempotencyService.findExistingResponse("key-1", "hash-1"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(sampleResponse));
        when(idempotencyService.acquireInFlightLock("key-1")).thenReturn("lock-token");
        when(transactionOrchestrator.executeBooking(validRequest, "key-1", "hash-1"))
                .thenThrow(new DataIntegrityViolationException("duplicate key"));

        BookingExecutionResult result = bookingFacade.bookFlight(validRequest, "key-1");

        assertThat(result.replayed()).isTrue();
        assertThat(result.response()).isEqualTo(sampleResponse);
        verify(idempotencyService).releaseInFlightLock("key-1", "lock-token");
    }

    @Test
    @DisplayName("bookFlight() - Should rethrow DataIntegrityViolationException when no record matches")
    void shouldRethrowDataIntegrityViolationIfNotReplayable() {
        when(idempotencyService.computeRequestHash(validRequest)).thenReturn("hash-1");
        when(idempotencyService.findExistingResponse("key-1", "hash-1")).thenReturn(Optional.empty());
        when(idempotencyService.acquireInFlightLock("key-1")).thenReturn("lock-token");
        when(transactionOrchestrator.executeBooking(validRequest, "key-1", "hash-1"))
                .thenThrow(new DataIntegrityViolationException("other constraint"));

        assertThatThrownBy(() -> bookingFacade.bookFlight(validRequest, "key-1"))
                .isInstanceOf(DataIntegrityViolationException.class);
        verify(idempotencyService).releaseInFlightLock("key-1", "lock-token");
    }

    @Test
    @DisplayName("cancelBookingByCustomer() - Should cancel booking, release seat, refund payment, and publish event")
    void shouldCancelBookingRefundAndPublishEvent() {
        Booking confirmedBooking = Booking.builder()
                .id(1L)
                .bookingCode("PNR-XYZ789")
                .flightId(101L)
                .customerEmail("john@example.com")
                .seatNumber("12A")
                .totalAmount(new BigDecimal("1500000"))
                .status(BookingStatus.CONFIRMED)
                .build();

        when(bookingService.cancelBookingByCustomer(1L, "Change plan")).thenReturn(confirmedBooking);

        bookingFacade.cancelBookingByCustomer(1L, "Change plan");

        verify(flightFacade).releaseSeat(101L, "12A");
        verify(paymentFacade).refundPayment(1L);

        ArgumentCaptor<BookingCancelledEvent> captor = ArgumentCaptor.forClass(BookingCancelledEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());

        BookingCancelledEvent capturedEvent = captor.getValue();
        assertThat(capturedEvent.bookingId()).isEqualTo(1L);
        assertThat(capturedEvent.reason()).isEqualTo("Change plan");
        assertThat(capturedEvent.refundedAmount()).isEqualByComparingTo("1500000");
    }
}
