package com.cnpm.flightbooking.booking.event;

import java.math.BigDecimal;

public record BookingConfirmedEvent(
        Long bookingId,
        String bookingCode,
        String customerEmail,
        String flightNumber,
        String seatNumber,
        BigDecimal totalAmount
) {
}
