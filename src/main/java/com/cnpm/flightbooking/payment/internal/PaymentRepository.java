package com.cnpm.flightbooking.payment.internal;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

interface PaymentRepository extends JpaRepository<PaymentTransaction, Long> {
    Optional<PaymentTransaction> findTopByBookingIdAndStatusOrderByTransactionDateDesc(Long bookingId, PaymentStatus status);
}
