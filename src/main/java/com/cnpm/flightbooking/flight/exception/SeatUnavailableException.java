package com.cnpm.flightbooking.flight.exception;

import com.cnpm.flightbooking.common.exception.BusinessException;
import org.springframework.http.HttpStatus;

public class SeatUnavailableException extends BusinessException {

    public SeatUnavailableException(String seatNumber, Long flightId) {
        super(
                String.format("Seat %s on flight ID %d is already reserved or currently locked by another transaction", seatNumber, flightId),
                HttpStatus.CONFLICT
        );
    }

    public SeatUnavailableException(String message) {
        super(message, HttpStatus.CONFLICT);
    }
}
