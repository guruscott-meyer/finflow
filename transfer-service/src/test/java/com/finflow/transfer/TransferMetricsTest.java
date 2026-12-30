package com.finflow.transfer;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import io.micrometer.core.instrument.MeterRegistry;

@SpringBootTest
@Import(PostgresTestConfig.class)
class TransferMetricsTest {

    @Autowired
    TransferService transfers;

    @Autowired
    TransferMetrics metrics;

    @Autowired
    MeterRegistry registry;

    @Autowired
    JdbcClient jdbc;

    private Transfer newTransfer() {
        return transfers.request("user-" + UUID.randomUUID(), "key-" + UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("10"), "INR").transfer();
    }

    private double gauge(String name, String status) {
        return registry.get(name).tag("status", status).gauge().value();
    }

    @Test
    void countsTransfersThatAreWaitingForAnAnswer() {
        newTransfer();

        metrics.refresh();

        assertThat(gauge("finflow.transfers.in.flight", "PENDING")).isGreaterThanOrEqualTo(1.0);
        assertThat(gauge("finflow.transfers.by.status", "PENDING")).isGreaterThanOrEqualTo(1.0);
    }

    @Test
    void reportsHowLongTheOldestUnfinishedTransferHasWaited() {
        Transfer t = newTransfer();
        jdbc.sql("UPDATE transfers SET updated_at = now() - interval '10 minutes' WHERE id = :id")
                .param("id", t.id()).update();

        metrics.refresh();

        assertThat(registry.get("finflow.transfers.oldest.in.flight.seconds").gauge().value())
                .isGreaterThanOrEqualTo(590.0);
    }
}
