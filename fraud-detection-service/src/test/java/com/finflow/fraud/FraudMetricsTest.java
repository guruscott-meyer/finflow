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

import com.finflow.events.TransferCompleted;

import io.micrometer.core.instrument.MeterRegistry;

@SpringBootTest
@Import(PostgresTestConfig.class)
class FraudMetricsTest {

    @Autowired
    FraudService fraud;

    @Autowired
    FraudMetrics metrics;

    @Autowired
    MeterRegistry registry;

    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    void resetRules() {
        jdbc.sql("UPDATE fraud_rules SET enabled = TRUE, amount_threshold = 50000 WHERE code = 'AMOUNT_THRESHOLD'")
                .update();
        jdbc.sql("UPDATE fraud_rules SET enabled = TRUE, max_transfers = 5, window_seconds = 60 "
                + "WHERE code = 'VELOCITY'").update();
    }

    @Test
    void countsFlaggedTransfersPerRule() {
        TransferCompleted event = new TransferCompleted(UUID.randomUUID(), Instant.now(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("90000"), "INR", "sender-" + UUID.randomUUID());
        assertThat(fraud.evaluate(event)).isTrue();

        metrics.refresh();

        assertThat(registry.get("finflow.fraud.flags").tag("reason", "AMOUNT_THRESHOLD").gauge().value())
                .isGreaterThanOrEqualTo(1.0);
    }
}
