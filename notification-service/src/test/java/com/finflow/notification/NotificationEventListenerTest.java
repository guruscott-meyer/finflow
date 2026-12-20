package com.finflow.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.finflow.events.FinflowMessage;
import com.finflow.events.TransferCompleted;
import com.finflow.events.TransferFlagged;

/** Feeds the listeners the same JSON that would arrive from Kafka; no broker needed. */
@SpringBootTest
@Import(PostgresTestConfig.class)
class NotificationEventListenerTest {

    @Autowired
    NotificationEventListener listener;

    @Autowired
    NotificationService notifications;

    @Autowired
    ObjectMapper mapper;

    private String json(FinflowMessage message) throws Exception {
        return mapper.writerFor(FinflowMessage.class).writeValueAsString(message);
    }

    @Test
    void transferEventsBecomeUserNotifications() throws Exception {
        String sender = "user-" + UUID.randomUUID();
        UUID transferId = UUID.randomUUID();
        TransferCompleted event = new TransferCompleted(UUID.randomUUID(), Instant.now(), transferId,
                UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("75"), "INR", sender);

        listener.onTransferEvent(json(event));
        listener.onTransferEvent(json(event)); // duplicate delivery

        assertThat(notifications.forUser(sender, false)).hasSize(1);
    }

    @Test
    void fraudEventsBecomeOpsAlerts() throws Exception {
        UUID transferId = UUID.randomUUID();
        TransferFlagged event = new TransferFlagged(UUID.randomUUID(), Instant.now(), transferId,
                UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("75000"), "INR", "alice", "AMOUNT_THRESHOLD");

        listener.onFraudEvent(json(event));

        assertThat(notifications.forTransfer(transferId)).singleElement()
                .satisfies(n -> assertThat(n.audience()).isEqualTo("OPS"));
    }
}
