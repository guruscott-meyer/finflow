package com.finflow.transfer;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finflow.events.FinflowMessage;
import com.finflow.events.Topics;

@Component
public class AccountEventListener {

    private final ObjectMapper mapper;
    private final TransferSaga saga;

    public AccountEventListener(ObjectMapper mapper, TransferSaga saga) {
        this.mapper = mapper;
        this.saga = saga;
    }

    @KafkaListener(topics = Topics.ACCOUNT_EVENTS, groupId = "transfer-service")
    void onMessage(String payload) throws JsonProcessingException {
        saga.handle(mapper.readValue(payload, FinflowMessage.class));
    }
}
