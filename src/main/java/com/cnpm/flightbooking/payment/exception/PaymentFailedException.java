package com.cnpm.flightbooking.payment.exception;

import com.cnpm.flightbooking.common.exception.BusinessException;
import org.springframework.http.HttpStatus;

public class PaymentFailedException extends BusinessException {

    public PaymentFailedException(String reason) {
        super(
                String.format("Payment processing failed: %s", reason != null ? reason : "Unknown reason"),
                HttpStatus.BAD_REQUEST
        );
    }

    public PaymentFailedException(String reason, Throwable cause) {
        super(
                String.format("Payment processing failed: %s", reason != null ? reason : "Unknown reason"),
                HttpStatus.BAD_REQUEST
        );
        initCause(cause);
    }
}
