package com.cnpm.flightbooking.flight.internal;

import com.cnpm.flightbooking.flight.dto.FlightResponse;
import com.cnpm.flightbooking.flight.dto.SeatAvailabilityResponse;
import com.cnpm.flightbooking.flight.dto.SeatHoldResponse;
import com.cnpm.flightbooking.flight.dto.SeatStatus;
import com.cnpm.flightbooking.flight.exception.FlightNotFoundException;
import com.cnpm.flightbooking.flight.exception.SeatHoldExpiredException;
import com.cnpm.flightbooking.flight.exception.SeatNotFoundException;
import com.cnpm.flightbooking.flight.exception.SeatUnavailableException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class FlightFacadeImplTest {

    @Mock
    private FlightRepository flightRepository;

    @Mock
    private FlightSeatRepository flightSeatRepository;

    @Mock
    private SeatHoldStore seatHoldStore;

    private SeatHoldProperties seatHoldProperties;
    private FlightFacadeImpl flightFacade;

    private Flight sampleFlight;
    private FlightSeat sampleSeat;

    @BeforeEach
    void setUp() {
        seatHoldProperties = new SeatHoldProperties();
        seatHoldProperties.setTtl(Duration.ofMinutes(10));
        seatHoldProperties.setTransientLockTtl(Duration.ofSeconds(30));

        flightFacade = new FlightFacadeImpl(
                flightRepository,
                flightSeatRepository,
                seatHoldStore,
                seatHoldProperties
        );

        sampleFlight = Flight.builder()
                .id(1L)
                .flightNumber("VN-123")
                .totalSeats(50)
                .availableSeats(50)
                .basePrice(BigDecimal.valueOf(1500000))
                .build();

        sampleSeat = FlightSeat.builder()
                .id(10L)
                .flightId(1L)
                .seatNumber("12A")
                .seatClass(SeatClass.ECONOMY)
                .isReserved(false)
                .build();
    }

    @Nested
    @DisplayName("Input Validation")
    class ValidateInputTests {

        @Test
        @DisplayName("Should reject null or non-positive flightId")
        void shouldThrowWhenFlightIdIsInvalid() {
            assertThatThrownBy(() -> flightFacade.reserveSeat(null, "12A"))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> flightFacade.reserveSeat(-5L, "12A"))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @ParameterizedTest
        @ValueSource(strings = {"", "0A", "12Z", "123A", "A12", "12a"})
        @DisplayName("Should reject invalid seat number format")
        void shouldThrowWhenSeatFormatIsInvalid(String invalidSeat) {
            assertThatThrownBy(() -> flightFacade.reserveSeat(1L, invalidSeat))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    @DisplayName("holdSeat() and releaseHold()")
    class HoldSeatTests {

        @Test
        @DisplayName("Should acquire Redis hold and return token + expiry")
        void shouldHoldSeatSuccessfully() {
            given(flightRepository.findById(1L)).willReturn(Optional.of(sampleFlight));
            given(flightSeatRepository.findByFlightIdAndSeatNumber(1L, "12A")).willReturn(Optional.of(sampleSeat));
            given(seatHoldStore.tryAcquire(eq(1L), eq("12A"), anyString(), eq(Duration.ofMinutes(10))))
                    .willReturn(true);

            SeatHoldResponse response = flightFacade.holdSeat(1L, "12A");

            assertThat(response.flightId()).isEqualTo(1L);
            assertThat(response.seatNumber()).isEqualTo("12A");
            assertThat(response.holdToken()).isNotBlank();
            assertThat(response.expiresAt()).isNotNull();
        }

        @Test
        @DisplayName("Should throw SeatUnavailableException when seat is already reserved or held")
        void shouldThrowWhenAlreadyReservedOrHeld() {
            sampleSeat.setIsReserved(true);
            given(flightRepository.findById(1L)).willReturn(Optional.of(sampleFlight));
            given(flightSeatRepository.findByFlightIdAndSeatNumber(1L, "12A")).willReturn(Optional.of(sampleSeat));

            assertThatThrownBy(() -> flightFacade.holdSeat(1L, "12A"))
                    .isInstanceOf(SeatUnavailableException.class);

            sampleSeat.setIsReserved(false);
            given(seatHoldStore.tryAcquire(eq(1L), eq("12A"), anyString(), any())).willReturn(false);

            assertThatThrownBy(() -> flightFacade.holdSeat(1L, "12A"))
                    .isInstanceOf(SeatUnavailableException.class);
        }

        @Test
        @DisplayName("Should release hold when owned and throw SeatHoldExpiredException when not owned")
        void shouldReleaseHoldSafely() {
            given(seatHoldStore.releaseIfOwned(1L, "12A", "tok-1")).willReturn(true);
            flightFacade.releaseHold(1L, "12A", "tok-1");

            given(seatHoldStore.releaseIfOwned(1L, "12A", "wrong")).willReturn(false);
            assertThatThrownBy(() -> flightFacade.releaseHold(1L, "12A", "wrong"))
                    .isInstanceOf(SeatHoldExpiredException.class);
        }
    }

    @Nested
    @DisplayName("reserveSeat()")
    class ReserveSeatTests {

        @Test
        @DisplayName("Direct booking: returns false immediately when transient Redis lock fails")
        void shouldReturnFalseWhenTransientLockFails() {
            given(seatHoldStore.tryAcquire(eq(1L), eq("12A"), anyString(), eq(Duration.ofSeconds(30))))
                    .willReturn(false);

            boolean result = flightFacade.reserveSeat(1L, "12A");

            assertThat(result).isFalse();
            verifyNoInteractions(flightRepository, flightSeatRepository);
        }

        @Test
        @DisplayName("Direct booking: reserves seat, decrements counter, and cleans transient lock")
        void shouldReserveDirectlyAndCleanTransientLock() {
            given(seatHoldStore.tryAcquire(eq(1L), eq("12A"), anyString(), eq(Duration.ofSeconds(30))))
                    .willReturn(true);
            given(flightRepository.existsById(1L)).willReturn(true);
            given(flightSeatRepository.findByFlightIdAndSeatNumberForUpdate(1L, "12A"))
                    .willReturn(Optional.of(sampleSeat));
            given(flightRepository.decrementAvailableSeats(1L)).willReturn(1);

            boolean result = flightFacade.reserveSeat(1L, "12A");

            assertThat(result).isTrue();
            assertThat(sampleSeat.getIsReserved()).isTrue();
            verify(flightSeatRepository).save(sampleSeat);
            verify(seatHoldStore).releaseIfOwned(eq(1L), eq("12A"), anyString());
        }

        @Test
        @DisplayName("Hold-token booking: throws SeatHoldExpiredException if token invalid or expired")
        void shouldThrowWhenHoldTokenInvalid() {
            given(seatHoldStore.isOwnedBy(1L, "12A", "expired")).willReturn(false);

            assertThatThrownBy(() -> flightFacade.reserveSeat(1L, "12A", "expired"))
                    .isInstanceOf(SeatHoldExpiredException.class);

            verifyNoInteractions(flightRepository, flightSeatRepository);
        }

        @Test
        @DisplayName("Hold-token booking: reserves seat and releases hold token")
        void shouldReserveWithValidHoldToken() {
            given(seatHoldStore.isOwnedBy(1L, "12A", "valid-tok")).willReturn(true);
            given(flightRepository.existsById(1L)).willReturn(true);
            given(flightSeatRepository.findByFlightIdAndSeatNumberForUpdate(1L, "12A"))
                    .willReturn(Optional.of(sampleSeat));
            given(flightRepository.decrementAvailableSeats(1L)).willReturn(1);

            boolean result = flightFacade.reserveSeat(1L, "12A", "valid-tok");

            assertThat(result).isTrue();
            assertThat(sampleSeat.getIsReserved()).isTrue();
            verify(seatHoldStore).releaseIfOwned(1L, "12A", "valid-tok");
        }

        @Test
        @DisplayName("Throws FlightNotFoundException or SeatNotFoundException and releases transient lock")
        void shouldThrowNotFoundExceptions() {
            given(seatHoldStore.tryAcquire(eq(1L), eq("12A"), anyString(), any())).willReturn(true);
            given(flightRepository.existsById(1L)).willReturn(false);

            assertThatThrownBy(() -> flightFacade.reserveSeat(1L, "12A"))
                    .isInstanceOf(FlightNotFoundException.class);
            verify(seatHoldStore).releaseIfOwned(eq(1L), eq("12A"), anyString());

            given(flightRepository.existsById(1L)).willReturn(true);
            given(flightSeatRepository.findByFlightIdAndSeatNumberForUpdate(1L, "12A"))
                    .willReturn(Optional.empty());

            assertThatThrownBy(() -> flightFacade.reserveSeat(1L, "12A"))
                    .isInstanceOf(SeatNotFoundException.class);
        }
    }

    @Nested
    @DisplayName("releaseSeat(), getFlightById(), getFlightSeats()")
    class QueryAndReleaseTests {

        @Test
        @DisplayName("releaseSeat() resets isReserved and increments available seats")
        void shouldReleaseReservedSeat() {
            sampleSeat.setIsReserved(true);
            given(flightSeatRepository.findByFlightIdAndSeatNumberForUpdate(1L, "12A"))
                    .willReturn(Optional.of(sampleSeat));

            flightFacade.releaseSeat(1L, "12A");

            assertThat(sampleSeat.getIsReserved()).isFalse();
            verify(flightSeatRepository).save(sampleSeat);
            verify(flightRepository).incrementAvailableSeats(1L);
        }

        @Test
        @DisplayName("getFlightById() returns flight DTO")
        void shouldReturnFlightById() {
            given(flightRepository.findById(1L)).willReturn(Optional.of(sampleFlight));

            FlightResponse response = flightFacade.getFlightById(1L);

            assertThat(response.flightNumber()).isEqualTo("VN-123");
            assertThat(response.availableSeats()).isEqualTo(50);
        }

        @Test
        @DisplayName("getFlightSeats() maps AVAILABLE, HELD, and RESERVED statuses")
        void shouldReturnSeatAvailability() {
            FlightSeat s1 = FlightSeat.builder().flightId(1L).seatNumber("1A").seatClass(SeatClass.BUSINESS).isReserved(true).build();
            FlightSeat s2 = FlightSeat.builder().flightId(1L).seatNumber("1B").seatClass(SeatClass.BUSINESS).isReserved(false).build();
            FlightSeat s3 = FlightSeat.builder().flightId(1L).seatNumber("2A").seatClass(SeatClass.ECONOMY).isReserved(false).build();

            given(flightRepository.existsById(1L)).willReturn(true);
            given(flightSeatRepository.findByFlightIdOrderBySeatNumberAsc(1L)).willReturn(List.of(s1, s2, s3));
            given(seatHoldStore.findHeldSeatNumbers(1L, List.of("1B", "2A"))).willReturn(Set.of("1B"));

            List<SeatAvailabilityResponse> result = flightFacade.getFlightSeats(1L);

            assertThat(result).hasSize(3);
            assertThat(result.get(0).status()).isEqualTo(SeatStatus.RESERVED);
            assertThat(result.get(1).status()).isEqualTo(SeatStatus.HELD);
            assertThat(result.get(2).status()).isEqualTo(SeatStatus.AVAILABLE);
        }
    }
}
