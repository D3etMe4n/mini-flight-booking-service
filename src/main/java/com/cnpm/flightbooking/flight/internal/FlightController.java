package com.cnpm.flightbooking.flight.internal;

import com.cnpm.flightbooking.flight.FlightFacade;
import com.cnpm.flightbooking.flight.dto.FlightResponse;
import com.cnpm.flightbooking.flight.dto.SeatAvailabilityResponse;
import com.cnpm.flightbooking.flight.dto.SeatHoldResponse;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@Validated
@RestController
@RequestMapping("/api/v1/flights")
@RequiredArgsConstructor
public class FlightController {

    private final FlightFacade flightFacade;

    @GetMapping("/{flightId}")
    public ResponseEntity<FlightResponse> getFlight(@PathVariable @Positive Long flightId) {
        return ResponseEntity.ok(flightFacade.getFlightById(flightId));
    }

    @GetMapping("/{flightId}/seats")
    public ResponseEntity<List<SeatAvailabilityResponse>> getFlightSeats(@PathVariable @Positive Long flightId) {
        return ResponseEntity.ok(flightFacade.getFlightSeats(flightId));
    }

    @PostMapping("/{flightId}/seats/{seatNumber}/hold")
    public ResponseEntity<SeatHoldResponse> holdSeat(
            @PathVariable @Positive Long flightId,
            @PathVariable @Pattern(regexp = "^[1-9][0-9]?[A-F]$", message = "Invalid seat format (e.g., 1A, 12A, max 99F)") String seatNumber) {
        SeatHoldResponse response = flightFacade.holdSeat(flightId, seatNumber);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @DeleteMapping("/{flightId}/seats/{seatNumber}/hold")
    public ResponseEntity<Void> releaseHold(
            @PathVariable @Positive Long flightId,
            @PathVariable @Pattern(regexp = "^[1-9][0-9]?[A-F]$", message = "Invalid seat format (e.g., 1A, 12A, max 99F)") String seatNumber,
            @RequestHeader("X-Hold-Token") @NotBlank(message = "X-Hold-Token header must not be blank") String holdToken) {
        flightFacade.releaseHold(flightId, seatNumber, holdToken);
        return ResponseEntity.noContent().build();
    }
}
