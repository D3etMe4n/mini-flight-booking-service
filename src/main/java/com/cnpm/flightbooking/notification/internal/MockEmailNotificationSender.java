package com.cnpm.flightbooking.notification.internal;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
class MockEmailNotificationSender implements NotificationSender {

    @Override
    public void sendEmail(String recipient, String title, String content) {
        if (recipient == null || recipient.isBlank()) {
            throw new IllegalArgumentException("Customer email address is empty");
        }
        log.info("Dispatched email notification to {} with title '{}'", recipient, title);
    }
}
