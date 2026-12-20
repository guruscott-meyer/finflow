package com.finflow.fraud;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.finflow.events.FinflowMessage;
import com.finflow.events.TransferCompleted;
import com.finflow.events.TransferFailed;

/** Feeds the listener the same JSON that would arrive from Kafka; no broker needed. */
@SpringBootTest
@Import(PostgresTestConfig.class)
class TransferEventListenerTest {

    @Autowired
    TransferEventListener listener;

    @Autowired
    FraudService fraud;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ObjectMapper mapper;

    @BeforeEach
    void resetRules() {
        jdbc.sql("UPDATE fraud_rules SET enabled = TRUE, amount_threshold = 50000 WHERE code = 'AMOUNT_THRESHOLD'")
                .update();
        jdbc.sql("UPDATE fraud_rules SET enabled = TRUE, max_transfers = 5, window_seconds = 60 "
                + "WHERE code = 'VELOCITY'").update();
    }

    private String json(FinflowMessage message) throws Exception {
        return mapper.writerFor(FinflowMessage.class).writeValueAsString(message);
    }

    private boolean isObserved(UUID transferId) {
        return jdbc.sql("SELECT count(*) FROM observed_transfers WHERE transfer_id = :id")
                .param("id", transferId).query(Long.class).single() > 0;
    }

    @Test
    void completedTransferAboveTheThresholdIsFlagged() throws Exception {
        UUID transferId = UUID.randomUUID();

        listener.onMessage(json(new TransferCompleted(UUID.randomUUID(), Instant.now(), transferId,
                UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("75000"), "INR", "sender-" + UUID.randomUUID())));

        assertThat(fraud.recentFlags()).anyMatch(f -> f.transferId().equals(transferId));
    }

    @Test
    void failedTransfersAreNotEvaluated() throws Exception {
        UUID transferId = UUID.randomUUID();

        listener.onMessage(json(new TransferFailed(UUID.randomUUID(), Instant.now(), transferId,
                UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("75000"), "INR", "alice",
                "INSUFFICIENT_FUNDS")));

        assertThat(isObserved(transferId)).isFalse();
    }
}
