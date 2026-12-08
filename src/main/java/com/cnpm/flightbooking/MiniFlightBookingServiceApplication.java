package com.cnpm.flightbooking;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class MiniFlightBookingServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(MiniFlightBookingServiceApplication.class, args);
    }
}
