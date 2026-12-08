package com.cnpm.flightbooking.flight.internal;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface FlightRepository extends JpaRepository<Flight, Long> {

    @Modifying
    @Query("UPDATE Flight f SET f.availableSeats = f.availableSeats - 1 WHERE f.id = :flightId AND f.availableSeats > 0")
    int decrementAvailableSeats(@Param("flightId") Long flightId);

    @Modifying
    @Query("UPDATE Flight f SET f.availableSeats = f.availableSeats + 1 WHERE f.id = :flightId AND f.availableSeats < f.totalSeats")
    int incrementAvailableSeats(@Param("flightId") Long flightId);
}
