package com.cnpm.flightbooking.flight.dto;

import lombok.Builder;

@Builder
public record SeatAvailabilityResponse(
        String seatNumber,
        String seatClass,
        SeatStatus status
) {
}
