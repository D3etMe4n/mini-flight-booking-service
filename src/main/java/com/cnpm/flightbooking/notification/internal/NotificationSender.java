package com.cnpm.flightbooking.notification.internal;

public interface NotificationSender {
    void sendEmail(String recipient, String title, String content);
}
