package com.cnpm.flightbooking.payment.internal;

import com.cnpm.flightbooking.payment.CustomerType;
import com.cnpm.flightbooking.payment.internal.strategy.ChildrenPricingStrategy;
import com.cnpm.flightbooking.payment.internal.strategy.StandardPricingStrategy;
import com.cnpm.flightbooking.payment.internal.strategy.VipPricingStrategy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PricingStrategyFactoryTest {

    @Test
    @DisplayName("Resolves registered strategies and rejects missing or null customer types")
    void shouldResolveRegisteredStrategies() {
        PricingStrategyFactory factory = new PricingStrategyFactory(List.of(
                new StandardPricingStrategy(),
                new VipPricingStrategy(),
                new ChildrenPricingStrategy()
        ));

        assertThat(factory.getStrategy(CustomerType.STANDARD)).isInstanceOf(StandardPricingStrategy.class);
        assertThat(factory.getStrategy(CustomerType.VIP)).isInstanceOf(VipPricingStrategy.class);
        assertThat(factory.getStrategy(CustomerType.CHILDREN)).isInstanceOf(ChildrenPricingStrategy.class);

        assertThatThrownBy(() -> factory.getStrategy(null))
                .isInstanceOf(IllegalArgumentException.class);

        PricingStrategyFactory incompleteFactory = new PricingStrategyFactory(List.of(new StandardPricingStrategy()));
        assertThatThrownBy(() -> incompleteFactory.getStrategy(CustomerType.VIP))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
