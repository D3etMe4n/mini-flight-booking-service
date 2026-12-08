package com.cnpm.flightbooking.booking;

import com.cnpm.flightbooking.booking.dto.*;

import java.util.List;

public interface BookingFacade {

    BookingExecutionResult bookFlight(BookingRequest request, String idempotencyKey);

    default BookingResponse bookFlight(BookingRequest request) {
        return bookFlight(request, null).response();
    }

    BookingDetailResponse getBookingByCode(String bookingCode);

    List<BookingSummaryResponse> getBookingsByCustomerEmail(String email);

    void cancelBookingByCustomer(Long bookingId, String reason);
}
