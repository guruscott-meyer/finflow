package com.finflow.transfer;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Business numbers for the dashboards, read from the database every 15 seconds:
 * how many transfers are in each status, how long the oldest unfinished one has waited,
 * and how many are stuck. (Every copy of the service reports the same numbers, so
 * dashboards take the maximum, not the sum.)
 */
@Component
public class TransferMetrics {

    private static final Logger log = LoggerFactory.getLogger(TransferMetrics.class);
    private static final List<TransferStatus> IN_FLIGHT = List.of(TransferStatus.PENDING,
            TransferStatus.DEBITED, TransferStatus.COMPENSATING, TransferStatus.REVERSING);

    private final JdbcClient jdbc;
    private final Map<TransferStatus, AtomicLong> byStatus = new EnumMap<>(TransferStatus.class);
    private final AtomicLong escalated = new AtomicLong();
    private volatile double oldestInFlightSeconds;

    public TransferMetrics(JdbcClient jdbc, MeterRegistry registry) {
        this.jdbc = jdbc;
        for (TransferStatus status : TransferStatus.values()) {
            AtomicLong value = new AtomicLong();
            byStatus.put(status, value);
            Gauge.builder("finflow.transfers.by.status", value, AtomicLong::doubleValue)
                    .description("All transfers, by status")
                    .tag("status", status.name())
                    .register(registry);
            if (IN_FLIGHT.contains(status)) {
                Gauge.builder("finflow.transfers.in.flight", value, AtomicLong::doubleValue)
                        .description("Transfers still waiting for an answer, by status")
                        .tag("status", status.name())
                        .register(registry);
            }
        }
        Gauge.builder("finflow.transfers.oldest.in.flight.seconds", this, m -> m.oldestInFlightSeconds)
                .description("How long the oldest unfinished transfer has been in its current status")
                .baseUnit("seconds")
                .register(registry);
        Gauge.builder("finflow.transfers.escalated", escalated, AtomicLong::doubleValue)
                .description("Unfinished transfers that were escalated to the operations team")
                .register(registry);
    }

    @Scheduled(fixedDelay = 15000, initialDelay = 10000)
    public void refresh() {
        try {
            Map<String, Long> counts = new HashMap<>();
            for (Object[] row : jdbc.sql("SELECT status, count(*) AS n FROM transfers GROUP BY status")
                    .query((rs, i) -> new Object[] {rs.getString("status"), rs.getLong("n")}).list()) {
                counts.put((String) row[0], (Long) row[1]);
            }
            for (TransferStatus status : TransferStatus.values()) {
                byStatus.get(status).set(counts.getOrDefault(status.name(), 0L));
            }

            oldestInFlightSeconds = jdbc.sql("""
                    SELECT COALESCE(EXTRACT(EPOCH FROM (now() - min(updated_at))), 0)
                    FROM transfers WHERE status IN ('PENDING', 'DEBITED', 'COMPENSATING', 'REVERSING')
                    """).query(Double.class).single();

            escalated.set(jdbc.sql("""
                    SELECT count(*) FROM transfers
                    WHERE escalated_at IS NOT NULL
                      AND status IN ('PENDING', 'DEBITED', 'COMPENSATING', 'REVERSING')
                    """).query(Long.class).single());
        } catch (RuntimeException e) {
            log.debug("Could not read the transfer numbers: {}", e.toString());
        }
    }
}
