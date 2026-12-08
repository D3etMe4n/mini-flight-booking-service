package com.cnpm.flightbooking.booking.exception;

import com.cnpm.flightbooking.common.exception.BusinessException;
import org.springframework.http.HttpStatus;

public class IdempotencyConflictException extends BusinessException {

    public IdempotencyConflictException(String message) {
        super(message, HttpStatus.CONFLICT);
    }
}
