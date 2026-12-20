package com.finflow.fraud;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finflow.events.FinflowMessage;
import com.finflow.events.Topics;
import com.finflow.events.TransferCompleted;

@Component
public class TransferEventListener {

    private final ObjectMapper mapper;
    private final FraudService fraud;

    public TransferEventListener(ObjectMapper mapper, FraudService fraud) {
        this.mapper = mapper;
        this.fraud = fraud;
    }

    @KafkaListener(topics = Topics.TRANSFER_EVENTS, groupId = "fraud-service")
    void onMessage(String payload) throws JsonProcessingException {
        FinflowMessage message = mapper.readValue(payload, FinflowMessage.class);
        if (message instanceof TransferCompleted completed) {
            fraud.evaluate(completed);
        }
        // Failed and reversed transfers are not evaluated: only money that actually moved is at risk.
    }
}
