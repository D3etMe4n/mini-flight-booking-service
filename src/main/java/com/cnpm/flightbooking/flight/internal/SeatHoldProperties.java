package com.cnpm.flightbooking.flight.internal;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@Getter
@Setter
@ConfigurationProperties(prefix = "app.seat-hold")
public class SeatHoldProperties {

    private Duration ttl = Duration.ofMinutes(10);
    private Duration transientLockTtl = Duration.ofSeconds(30);
}
