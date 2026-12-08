package com.cnpm.flightbooking.flight.dto;

import lombok.Builder;

import java.time.Instant;

@Builder
public record SeatHoldResponse(
        Long flightId,
        String seatNumber,
        String holdToken,
        Instant expiresAt
) {
}
