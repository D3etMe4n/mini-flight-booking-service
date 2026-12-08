package com.cnpm.flightbooking.flight.internal;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

interface FlightSeatRepository extends JpaRepository<FlightSeat, Long> {

    Optional<FlightSeat> findByFlightIdAndSeatNumber(Long flightId, String seatNumber);

    List<FlightSeat> findByFlightIdOrderBySeatNumberAsc(Long flightId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM FlightSeat s WHERE s.flightId = :flightId AND s.seatNumber = :seatNumber")
    Optional<FlightSeat> findByFlightIdAndSeatNumberForUpdate(@Param("flightId") Long flightId,
                                                               @Param("seatNumber") String seatNumber);
}
