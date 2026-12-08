package com.cnpm.flightbooking.booking.dto;

public record BookingExecutionResult(
        BookingResponse response,
        boolean replayed
) {
}
