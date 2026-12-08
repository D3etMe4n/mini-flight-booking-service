@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
                "flight",
                "flight :: dto",
                "flight :: exception",
                "payment",
                "payment :: dto",
                "payment :: exception",
                "common",
                "common :: exception"
        }
)
package com.cnpm.flightbooking.booking;
