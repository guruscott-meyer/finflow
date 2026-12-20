package com.finflow.account;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finflow.events.FinflowMessage;
import com.finflow.events.Topics;

@Component
public class AccountCommandListener {

    private final ObjectMapper mapper;
    private final AccountCommandHandler handler;

    public AccountCommandListener(ObjectMapper mapper, AccountCommandHandler handler) {
        this.mapper = mapper;
        this.handler = handler;
    }

    @KafkaListener(topics = Topics.ACCOUNT_COMMANDS, groupId = "account-service")
    void onMessage(String payload) throws JsonProcessingException {
        handler.handle(mapper.readValue(payload, FinflowMessage.class));
    }
}
