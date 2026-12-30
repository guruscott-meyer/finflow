package com.finflow.events;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Publishes how many messages are waiting in the outbox and how long the oldest has waited. Both should
 * be about zero: a growing number means the service cannot reach Kafka.
 */
public class OutboxMetrics {

    private static final Logger log = LoggerFactory.getLogger(OutboxMetrics.class);

    private final JdbcClient jdbc;
    private volatile double pending;
    private volatile double oldestPendingSeconds;

    public OutboxMetrics(JdbcClient jdbc, MeterRegistry registry) {
        this.jdbc = jdbc;
        Gauge.builder("finflow.outbox.pending", this, m -> m.pending)
                .description("Messages saved in the outbox but not yet sent to Kafka")
                .register(registry);
        Gauge.builder("finflow.outbox.oldest.pending.seconds", this, m -> m.oldestPendingSeconds)
                .description("Age of the oldest message still waiting in the outbox")
                .baseUnit("seconds")
                .register(registry);
    }

    @Scheduled(fixedDelay = 10000, initialDelay = 15000)
    public void refresh() {
        try {
            double[] row = jdbc.sql("""
                    SELECT count(*) AS n,
                           COALESCE(EXTRACT(EPOCH FROM (now() - min(created_at))), 0) AS age
                    FROM outbox WHERE published_at IS NULL
                    """)
                    .query((rs, i) -> new double[] {rs.getLong("n"), rs.getDouble("age")})
                    .single();
            pending = row[0];
            oldestPendingSeconds = row[1];
        } catch (RuntimeException e) {
            log.debug("Could not read the outbox size: {}", e.toString());
        }
    }
}
