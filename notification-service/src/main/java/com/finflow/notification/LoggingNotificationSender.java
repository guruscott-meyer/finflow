package com.finflow.notification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class LoggingNotificationSender implements NotificationSender {

    private static final Logger log = LoggerFactory.getLogger(LoggingNotificationSender.class);

    @Override
    public void send(String audience, String recipient, String title, String message) {
        log.info("NOTIFY [{}] to {}: {} - {}", audience, recipient == null ? "ops team" : recipient, title, message);
    }
}
