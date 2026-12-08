package com.cnpm.flightbooking.booking.internal;

import com.cnpm.flightbooking.booking.BookingFacade;
import com.cnpm.flightbooking.booking.dto.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@Validated
@RestController
@RequestMapping("/api/v1/bookings")
@RequiredArgsConstructor
public class BookingController {

    private final BookingFacade bookingFacade;

    @PostMapping
    public ResponseEntity<BookingResponse> bookFlight(
            @RequestHeader(value = "Idempotency-Key", required = false)
            @Size(max = 64, message = "Idempotency-Key must not exceed 64 characters") String idempotencyKey,
            @Valid @RequestBody BookingRequest request) {
        BookingExecutionResult result = bookingFacade.bookFlight(request, idempotencyKey);
        if (result.replayed()) {
            return ResponseEntity.ok()
                    .header("Idempotency-Replayed", "true")
                    .body(result.response());
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(result.response());
    }

    @GetMapping("/{bookingCode}")
    public ResponseEntity<BookingDetailResponse> getBookingByCode(@PathVariable String bookingCode) {
        BookingDetailResponse response = bookingFacade.getBookingByCode(bookingCode);
        return ResponseEntity.ok(response);
    }

    @GetMapping
    public ResponseEntity<List<BookingSummaryResponse>> getBookingsByEmail(
            @RequestParam @Email(message = "Invalid email format") String email) {
        List<BookingSummaryResponse> responses = bookingFacade.getBookingsByCustomerEmail(email);
        return ResponseEntity.ok(responses);
    }

    @PostMapping("/{bookingId}/cancel")
    public ResponseEntity<Void> cancelBooking(
            @PathVariable @Positive(message = "Booking ID must be greater than zero") Long bookingId,
            @RequestParam @NotBlank(message = "Cancellation reason cannot be blank") String reason) {
        bookingFacade.cancelBookingByCustomer(bookingId, reason);
        return ResponseEntity.noContent().build();
    }
}
