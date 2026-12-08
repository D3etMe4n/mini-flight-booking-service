package com.cnpm.flightbooking.flight.internal;

import com.cnpm.flightbooking.flight.FlightFacade;
import com.cnpm.flightbooking.flight.dto.FlightResponse;
import com.cnpm.flightbooking.flight.dto.SeatAvailabilityResponse;
import com.cnpm.flightbooking.flight.dto.SeatHoldResponse;
import com.cnpm.flightbooking.flight.dto.SeatStatus;
import com.cnpm.flightbooking.flight.exception.FlightNotFoundException;
import com.cnpm.flightbooking.flight.exception.SeatHoldExpiredException;
import com.cnpm.flightbooking.flight.exception.SeatNotFoundException;
import com.cnpm.flightbooking.flight.exception.SeatUnavailableException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.regex.Pattern;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
class FlightFacadeImpl implements FlightFacade {

    private static final Predicate<String> SEAT_NUMBER_PREDICATE =
            Pattern.compile("^[1-9][0-9]?[A-F]$").asMatchPredicate();

    private final FlightRepository flightRepository;
    private final FlightSeatRepository flightSeatRepository;
    private final SeatHoldStore seatHoldStore;
    private final SeatHoldProperties seatHoldProperties;

    @Override
    public SeatHoldResponse holdSeat(Long flightId, String seatNumber) {
        checkFlightId(flightId);
        checkSeatNumber(seatNumber);

        Flight flight = flightRepository.findById(flightId)
                .orElseThrow(() -> new FlightNotFoundException(flightId));

        FlightSeat seat = flightSeatRepository.findByFlightIdAndSeatNumber(flightId, seatNumber)
                .orElseThrow(() -> new SeatNotFoundException(seatNumber, flightId));

        if (Boolean.TRUE.equals(seat.getIsReserved()) || flight.getAvailableSeats() <= 0) {
            throw new SeatUnavailableException(seatNumber, flightId);
        }

        String holdToken = UUID.randomUUID().toString();
        Duration ttl = seatHoldProperties.getTtl();
        boolean acquired = seatHoldStore.tryAcquire(flightId, seatNumber, holdToken, ttl);
        if (!acquired) {
            throw new SeatUnavailableException(seatNumber, flightId);
        }

        Instant expiresAt = Instant.now().plus(ttl);
        log.info("Acquired temporary hold for flightId={}, seat={}, expiresAt={}", flightId, seatNumber, expiresAt);

        return SeatHoldResponse.builder()
                .flightId(flightId)
                .seatNumber(seatNumber)
                .holdToken(holdToken)
                .expiresAt(expiresAt)
                .build();
    }

    @Override
    public void releaseHold(Long flightId, String seatNumber, String holdToken) {
        checkFlightId(flightId);
        checkSeatNumber(seatNumber);
        if (holdToken == null || holdToken.isBlank()) {
            throw new IllegalArgumentException("Hold token must not be blank");
        }

        boolean released = seatHoldStore.releaseIfOwned(flightId, seatNumber, holdToken);
        if (!released) {
            throw new SeatHoldExpiredException(seatNumber, flightId);
        }
        log.info("Released temporary hold for flightId={}, seat={}", flightId, seatNumber);
    }

    @Override
    @Transactional
    public boolean reserveSeat(Long flightId, String seatNumber, String holdToken) {
        checkFlightId(flightId);
        checkSeatNumber(seatNumber);

        if (holdToken != null && !holdToken.isBlank()) {
            return reserveWithExistingHold(flightId, seatNumber, holdToken);
        }
        return reserveWithTransientLock(flightId, seatNumber);
    }

    @Override
    @Transactional
    public void releaseSeat(Long flightId, String seatNumber) {
        checkFlightId(flightId);
        checkSeatNumber(seatNumber);

        flightSeatRepository.findByFlightIdAndSeatNumberForUpdate(flightId, seatNumber).ifPresent(seat -> {
            if (Boolean.TRUE.equals(seat.getIsReserved())) {
                seat.setIsReserved(false);
                flightSeatRepository.save(seat);
                flightRepository.incrementAvailableSeats(flightId);
                log.info("Released reserved seat {} on flightId={}", seatNumber, flightId);
            }
        });
    }

    @Override
    public FlightResponse getFlightById(Long flightId) {
        checkFlightId(flightId);
        Flight flight = flightRepository.findById(flightId)
                .orElseThrow(() -> new FlightNotFoundException(flightId));
        return FlightResponse.builder()
                .flightId(flight.getId())
                .flightNumber(flight.getFlightNumber())
                .availableSeats(flight.getAvailableSeats())
                .basePrice(flight.getBasePrice())
                .build();
    }

    @Override
    public List<SeatAvailabilityResponse> getFlightSeats(Long flightId) {
        checkFlightId(flightId);
        if (!flightRepository.existsById(flightId)) {
            throw new FlightNotFoundException(flightId);
        }

        List<FlightSeat> seats = flightSeatRepository.findByFlightIdOrderBySeatNumberAsc(flightId);
        List<String> unreservedSeatNumbers = seats.stream()
                .filter(seat -> !Boolean.TRUE.equals(seat.getIsReserved()))
                .map(FlightSeat::getSeatNumber)
                .toList();

        Set<String> heldSeatNumbers = seatHoldStore.findHeldSeatNumbers(flightId, unreservedSeatNumbers);

        return seats.stream()
                .map(seat -> {
                    SeatStatus status;
                    if (Boolean.TRUE.equals(seat.getIsReserved())) {
                        status = SeatStatus.RESERVED;
                    } else if (heldSeatNumbers.contains(seat.getSeatNumber())) {
                        status = SeatStatus.HELD;
                    } else {
                        status = SeatStatus.AVAILABLE;
                    }
                    return SeatAvailabilityResponse.builder()
                            .seatNumber(seat.getSeatNumber())
                            .seatClass(seat.getSeatClass().name())
                            .status(status)
                            .build();
                })
                .toList();
    }

    private boolean reserveWithExistingHold(Long flightId, String seatNumber, String holdToken) {
        if (!seatHoldStore.isOwnedBy(flightId, seatNumber, holdToken)) {
            throw new SeatHoldExpiredException(seatNumber, flightId);
        }

        boolean reserved = reserveSeatInDatabase(flightId, seatNumber);
        if (reserved) {
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        seatHoldStore.releaseIfOwned(flightId, seatNumber, holdToken);
                    }
                });
            } else {
                seatHoldStore.releaseIfOwned(flightId, seatNumber, holdToken);
            }
        }
        return reserved;
    }

    private boolean reserveWithTransientLock(Long flightId, String seatNumber) {
        String transientToken = UUID.randomUUID().toString();
        boolean acquired = seatHoldStore.tryAcquire(
                flightId,
                seatNumber,
                transientToken,
                seatHoldProperties.getTransientLockTtl()
        );
        if (!acquired) {
            return false;
        }

        boolean syncActive = TransactionSynchronizationManager.isSynchronizationActive();
        if (syncActive) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    seatHoldStore.releaseIfOwned(flightId, seatNumber, transientToken);
                }
            });
        }

        try {
            return reserveSeatInDatabase(flightId, seatNumber);
        } finally {
            if (!syncActive) {
                seatHoldStore.releaseIfOwned(flightId, seatNumber, transientToken);
            }
        }
    }

    private boolean reserveSeatInDatabase(Long flightId, String seatNumber) {
        if (!flightRepository.existsById(flightId)) {
            throw new FlightNotFoundException(flightId);
        }

        FlightSeat seat = flightSeatRepository.findByFlightIdAndSeatNumberForUpdate(flightId, seatNumber)
                .orElseThrow(() -> new SeatNotFoundException(seatNumber, flightId));

        if (Boolean.TRUE.equals(seat.getIsReserved())) {
            return false;
        }

        int updatedRows = flightRepository.decrementAvailableSeats(flightId);
        if (updatedRows == 0) {
            return false;
        }

        seat.setIsReserved(true);
        flightSeatRepository.save(seat);
        return true;
    }

    private void checkFlightId(Long flightId) {
        if (flightId == null || flightId <= 0) {
            throw new IllegalArgumentException("Illegal flight ID format");
        }
    }

    private void checkSeatNumber(String seatNumber) {
        if (seatNumber == null || !SEAT_NUMBER_PREDICATE.test(seatNumber)) {
            throw new IllegalArgumentException("Invalid seat number format");
        }
    }
}
