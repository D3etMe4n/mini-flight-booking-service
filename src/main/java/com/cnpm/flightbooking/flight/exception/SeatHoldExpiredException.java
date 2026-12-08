package com.cnpm.flightbooking.flight.exception;

import com.cnpm.flightbooking.common.exception.BusinessException;
import org.springframework.http.HttpStatus;

public class SeatHoldExpiredException extends BusinessException {

    public SeatHoldExpiredException(String seatNumber, Long flightId) {
        super(
                String.format("Seat hold for %s on flight ID %d is invalid or has expired", seatNumber, flightId),
                HttpStatus.CONFLICT
        );
    }

    public SeatHoldExpiredException(String message) {
        super(message, HttpStatus.CONFLICT);
    }
}
