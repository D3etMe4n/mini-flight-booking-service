package com.cnpm.flightbooking.payment.internal;

import com.cnpm.flightbooking.payment.CustomerType;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

@Component
public class PricingStrategyFactory {

    private final Map<CustomerType, PricingStrategy> strategyMap;

    public PricingStrategyFactory(List<PricingStrategy> strategies) {
        this.strategyMap = strategies.stream()
                .collect(Collectors.toUnmodifiableMap(
                        PricingStrategy::getCustomerType,
                        Function.identity()
                ));
    }

    public PricingStrategy getStrategy(CustomerType type) {
        if (type == null) {
            throw new IllegalArgumentException("Customer type must not be null");
        }
        return Optional.ofNullable(strategyMap.get(type))
                .orElseThrow(() -> new IllegalArgumentException("Payment strategy not found for customer type: " + type));
    }
}
