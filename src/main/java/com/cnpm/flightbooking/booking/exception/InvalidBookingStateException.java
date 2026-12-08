package com.cnpm.flightbooking.booking.exception;

import com.cnpm.flightbooking.common.exception.BusinessException;
import org.springframework.http.HttpStatus;

public class InvalidBookingStateException extends BusinessException {

    public InvalidBookingStateException(String message) {
        super(message, HttpStatus.BAD_REQUEST);
    }
}
