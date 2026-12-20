package com.finflow.notification;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finflow.events.FinflowMessage;
import com.finflow.events.Topics;

@Component
public class NotificationEventListener {

    private final ObjectMapper mapper;
    private final NotificationService notifications;

    public NotificationEventListener(ObjectMapper mapper, NotificationService notifications) {
        this.mapper = mapper;
        this.notifications = notifications;
    }

    @KafkaListener(topics = Topics.TRANSFER_EVENTS, groupId = "notification-service")
    void onTransferEvent(String payload) throws JsonProcessingException {
        notifications.handle(mapper.readValue(payload, FinflowMessage.class));
    }

    @KafkaListener(topics = Topics.FRAUD_EVENTS, groupId = "notification-service")
    void onFraudEvent(String payload) throws JsonProcessingException {
        notifications.handle(mapper.readValue(payload, FinflowMessage.class));
    }
}
