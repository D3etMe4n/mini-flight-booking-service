package com.cnpm.flightbooking.payment.internal;

import com.cnpm.flightbooking.payment.CustomerType;
import com.cnpm.flightbooking.payment.PaymentMethod;
import com.cnpm.flightbooking.payment.dto.PaymentQuoteResponse;
import com.cnpm.flightbooking.payment.dto.PaymentRequest;
import com.cnpm.flightbooking.payment.dto.PaymentResultResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PaymentFacadeImplTest {

    @Mock
    private PaymentRepository paymentRepository;

    @Mock
    private PricingStrategyFactory strategyFactory;

    @Mock
    private PricingStrategy pricingStrategy;

    @InjectMocks
    private PaymentFacadeImpl paymentService;

    @Nested
    @DisplayName("processPayment() - Input Validation")
    class ProcessPaymentValidationTests {

        @Test
        @DisplayName("Should throw IllegalArgumentException when request object is null")
        void shouldThrowExceptionWhenRequestIsNull() {
            assertThatThrownBy(() -> paymentService.processPayment(null))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Booking ID cannot be null and Base Price must be greater than zero");

            verifyNoInteractions(strategyFactory, paymentRepository);
        }

        @Test
        @DisplayName("Should throw IllegalArgumentException when bookingId is null")
        void shouldThrowExceptionWhenBookingIdIsNull() {
            assertThatThrownBy(() -> PaymentRequest.builder()
                    .bookingId(null)
                    .basePrice(new BigDecimal("1000000"))
                    .customerType(CustomerType.STANDARD)
                    .paymentMethod(PaymentMethod.VNPAY)
                    .rewardPoints(0)
                    .isHoliday(false)
                    .build())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Invalid booking ID");
        }

        @ParameterizedTest
        @NullSource
        @ValueSource(strings = {"0", "-100000"})
        @DisplayName("Should throw IllegalArgumentException when basePrice is null, zero, or negative")
        void shouldThrowExceptionWhenBasePriceIsInvalid(String priceValue) {
            BigDecimal basePrice = priceValue == null ? null : new BigDecimal(priceValue);

            assertThatThrownBy(() -> PaymentRequest.builder()
                    .bookingId(1L)
                    .basePrice(basePrice)
                    .customerType(CustomerType.STANDARD)
                    .paymentMethod(PaymentMethod.VNPAY)
                    .rewardPoints(0)
                    .isHoliday(false)
                    .build())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Base price must be greater than zero");
        }
    }

    @Nested
    @DisplayName("processPayment() - Execution & Limit")
    class ProcessPaymentExecutionTests {

        @Test
        @DisplayName("Should succeed and clamp discount to zero when holiday surcharge exceeds base price")
        void shouldClampDiscountToZeroOnHolidaySurcharge() {
            BigDecimal basePrice = new BigDecimal("1000000");
            BigDecimal finalAmount = new BigDecimal("1100000");

            PaymentRequest request = PaymentRequest.builder()
                    .bookingId(101L)
                    .basePrice(basePrice)
                    .customerType(CustomerType.STANDARD)
                    .paymentMethod(PaymentMethod.VNPAY)
                    .rewardPoints(0)
                    .isHoliday(true)
                    .build();

            given(strategyFactory.getStrategy(CustomerType.STANDARD)).willReturn(pricingStrategy);
            given(pricingStrategy.calculatePrice(basePrice, 0, true)).willReturn(finalAmount);

            PaymentResultResponse response = paymentService.processPayment(request);

            assertThat(response.isSuccess()).isTrue();
            assertThat(response.amountPaid()).isEqualByComparingTo(finalAmount);

            ArgumentCaptor<PaymentTransaction> captor = ArgumentCaptor.forClass(PaymentTransaction.class);
            verify(paymentRepository).save(captor.capture());
            assertThat(captor.getValue().getDiscountAmount()).isEqualByComparingTo(BigDecimal.ZERO);
        }

        @Test
        @DisplayName("Should fail and save FAILED status when final amount exceeds 100,000,000")
        void shouldFailPaymentWhenAmountExceedsPaymentLimit() {
            BigDecimal basePrice = new BigDecimal("120000000");
            BigDecimal finalAmount = new BigDecimal("110000000");

            PaymentRequest request = PaymentRequest.builder()
                    .bookingId(102L)
                    .basePrice(basePrice)
                    .customerType(CustomerType.VIP)
                    .paymentMethod(PaymentMethod.CREDIT_CARD)
                    .rewardPoints(0)
                    .isHoliday(true)
                    .build();

            given(strategyFactory.getStrategy(CustomerType.VIP)).willReturn(pricingStrategy);
            given(pricingStrategy.calculatePrice(basePrice, 0, true)).willReturn(finalAmount);

            PaymentResultResponse response = paymentService.processPayment(request);

            assertThat(response.isSuccess()).isFalse();
            assertThat(response.transactionRef()).isNull();
            assertThat(response.failureReason()).isEqualTo("Payment limit exceeded or invalid card.");

            ArgumentCaptor<PaymentTransaction> captor = ArgumentCaptor.forClass(PaymentTransaction.class);
            verify(paymentRepository).save(captor.capture());
            assertThat(captor.getValue().getStatus()).isEqualTo(PaymentStatus.FAILED);
        }
    }

    @Nested
    @DisplayName("quotePrice() and refundPayment()")
    class QuoteAndRefundTests {

        @Test
        @DisplayName("quotePrice() returns quoted prices without persisting")
        void shouldReturnQuoteWithoutDatabaseInteraction() {
            BigDecimal basePrice = new BigDecimal("2000000");
            BigDecimal finalAmount = new BigDecimal("1800000");

            given(strategyFactory.getStrategy(CustomerType.VIP)).willReturn(pricingStrategy);
            given(pricingStrategy.calculatePrice(basePrice, 50, false)).willReturn(finalAmount);

            PaymentQuoteResponse response = paymentService.quotePrice(basePrice, CustomerType.VIP, 50, false);

            assertThat(response.originalPrice()).isEqualByComparingTo(basePrice);
            assertThat(response.discountAmount()).isEqualByComparingTo("200000");
            assertThat(response.finalAmount()).isEqualByComparingTo(finalAmount);
            verifyNoInteractions(paymentRepository);
        }

        @Test
        @DisplayName("refundPayment() marks latest SUCCESS transaction as REFUNDED")
        void shouldRefundLatestSuccessfulTransaction() {
            PaymentTransaction tx = PaymentTransaction.builder()
                    .id(1L)
                    .bookingId(55L)
                    .status(PaymentStatus.SUCCESS)
                    .transactionRef("TXN-1")
                    .build();
            given(paymentRepository.findTopByBookingIdAndStatusOrderByTransactionDateDesc(55L, PaymentStatus.SUCCESS))
                    .willReturn(Optional.of(tx));

            paymentService.refundPayment(55L);

            assertThat(tx.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
            verify(paymentRepository).save(tx);
        }

        @Test
        @DisplayName("refundPayment() rejects invalid bookingId")
        void shouldRejectInvalidBookingIdOnRefund() {
            assertThatThrownBy(() -> paymentService.refundPayment(0L))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
