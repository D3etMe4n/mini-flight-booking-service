package com.cnpm.flightbooking.flight;

import com.cnpm.flightbooking.flight.dto.FlightResponse;
import com.cnpm.flightbooking.flight.dto.SeatAvailabilityResponse;
import com.cnpm.flightbooking.flight.dto.SeatHoldResponse;

import java.util.List;

public interface FlightFacade {

    SeatHoldResponse holdSeat(Long flightId, String seatNumber);

    void releaseHold(Long flightId, String seatNumber, String holdToken);

    default boolean reserveSeat(Long flightId, String seatNumber) {
        return reserveSeat(flightId, seatNumber, null);
    }

    boolean reserveSeat(Long flightId, String seatNumber, String holdToken);

    void releaseSeat(Long flightId, String seatNumber);

    FlightResponse getFlightById(Long flightId);

    List<SeatAvailabilityResponse> getFlightSeats(Long flightId);
}
