package com.finflow.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import io.micrometer.core.instrument.MeterRegistry;

@SpringBootTest
@Import(PostgresTestConfig.class)
class LedgerMetricsTest {

    @Autowired
    LedgerService ledger;

    @Autowired
    LedgerMetrics metrics;

    @Autowired
    MeterRegistry registry;

    @Test
    void publishesProofThatTheBooksBalance() {
        ledger.postTransfer(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("125"), "INR");

        metrics.refresh();

        assertThat(registry.get("finflow.ledger.journals").gauge().value()).isGreaterThanOrEqualTo(1.0);
        assertThat(registry.get("finflow.ledger.net.sum").gauge().value()).isBetween(-0.0001, 0.0001);
        assertThat(registry.get("finflow.ledger.unbalanced.journals").gauge().value()).isZero();
        assertThat(registry.get("finflow.ledger.incomplete.journals").gauge().value()).isZero();
    }
}
