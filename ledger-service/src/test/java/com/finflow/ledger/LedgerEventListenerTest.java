package com.finflow.ledger;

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
import com.finflow.events.TransferFailed;

/** Feeds the listener the same JSON that would arrive from Kafka; no broker needed. */
@SpringBootTest
@Import(PostgresTestConfig.class)
class LedgerEventListenerTest {

    @Autowired
    LedgerEventListener listener;

    @Autowired
    LedgerService ledger;

    @Autowired
    ObjectMapper mapper;

    private String json(FinflowMessage message) throws Exception {
        return mapper.writerFor(FinflowMessage.class).writeValueAsString(message);
    }

    @Test
    void completedTransferIsPostedToTheLedger() throws Exception {
        UUID transferId = UUID.randomUUID();
        UUID from = UUID.randomUUID();
        UUID to = UUID.randomUUID();
        TransferCompleted event = new TransferCompleted(UUID.randomUUID(), Instant.now(), transferId,
                from, to, new BigDecimal("75"), "INR", "alice");

        listener.onMessage(json(event));
        listener.onMessage(json(event)); // duplicate delivery

        assertThat(ledger.journalsForTransfer(transferId)).hasSize(1);
        assertThat(ledger.statement(from).netMovement()).isEqualByComparingTo("-75");
        assertThat(ledger.statement(to).netMovement()).isEqualByComparingTo("75");
    }

    @Test
    void failedTransferLeavesNoLedgerEntries() throws Exception {
        UUID transferId = UUID.randomUUID();
        TransferFailed event = new TransferFailed(UUID.randomUUID(), Instant.now(), transferId,
                UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("75"), "INR", "alice", "INSUFFICIENT_FUNDS");

        listener.onMessage(json(event));

        assertThat(ledger.journalsForTransfer(transferId)).isEmpty();
    }
}
