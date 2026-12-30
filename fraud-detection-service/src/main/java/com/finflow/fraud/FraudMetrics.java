package com.finflow.fraud;

import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.MultiGauge;
import io.micrometer.core.instrument.Tags;

/** How many transfers have been flagged, by the rule(s) that flagged them. */
@Component
public class FraudMetrics {

    private static final Logger log = LoggerFactory.getLogger(FraudMetrics.class);

    private final JdbcClient jdbc;
    private final MultiGauge flags;

    public FraudMetrics(JdbcClient jdbc, MeterRegistry registry) {
        this.jdbc = jdbc;
        this.flags = MultiGauge.builder("finflow.fraud.flags")
                .description("Transfers flagged as suspicious, by rule")
                .register(registry);
    }

    @Scheduled(fixedDelay = 15000, initialDelay = 10000)
    public void refresh() {
        try {
            List<MultiGauge.Row<?>> rows = new ArrayList<>();
            for (Object[] row : jdbc.sql("SELECT reason, count(*) AS n FROM fraud_flags GROUP BY reason")
                    .query((rs, i) -> new Object[] {rs.getString("reason"), rs.getLong("n")}).list()) {
                rows.add(MultiGauge.Row.of(Tags.of("reason", (String) row[0]), (Long) row[1]));
            }
            flags.register(rows, true);
        } catch (RuntimeException e) {
            log.debug("Could not read the fraud numbers: {}", e.toString());
        }
    }
}
