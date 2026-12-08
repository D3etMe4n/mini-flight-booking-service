package com.cnpm.flightbooking.notification.internal;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
class NotificationLogRecorder {

    private final NotificationLogRepository notificationLogRepository;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFailure(Long bookingId,
                              String recipient,
                              NotificationChannel channel,
                              String title,
                              String content,
                              String errorMessage) {
        NotificationLog notificationLog = NotificationLog.builder()
                .bookingId(bookingId)
                .recipient(recipient)
                .channel(channel)
                .title(title)
                .content(content)
                .status(NotificationStatus.FAILED)
                .errorMessage(errorMessage)
                .build();
        notificationLogRepository.save(notificationLog);
    }
}
