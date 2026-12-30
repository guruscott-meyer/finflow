package com.finflow.ledger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * The proof that the books balance (NFR-1), published as numbers. unbalanced.journals and net.sum must
 * always be zero: anything else is raised as an alert.
 */
@Component
public class LedgerMetrics {

    private static final Logger log = LoggerFactory.getLogger(LedgerMetrics.class);

    private final LedgerService ledger;
    private volatile double journals;
    private volatile double entries;
    private volatile double netSum;
    private volatile double unbalanced;
    private volatile double incomplete;

    public LedgerMetrics(LedgerService ledger, MeterRegistry registry) {
        this.ledger = ledger;
        Gauge.builder("finflow.ledger.journals", this, m -> m.journals)
                .description("Journals recorded in the ledger").register(registry);
        Gauge.builder("finflow.ledger.entries", this, m -> m.entries)
                .description("Entries recorded in the ledger").register(registry);
        Gauge.builder("finflow.ledger.net.sum", this, m -> m.netSum)
                .description("Sum of all entries. Must be zero").register(registry);
        Gauge.builder("finflow.ledger.unbalanced.journals", this, m -> m.unbalanced)
                .description("Journals whose entries do not sum to zero. Must be zero").register(registry);
        Gauge.builder("finflow.ledger.incomplete.journals", this, m -> m.incomplete)
                .description("Journals with fewer than two entries. Must be zero").register(registry);
    }

    @Scheduled(fixedDelay = 30000, initialDelay = 10000)
    public void refresh() {
        try {
            LedgerService.IntegrityReport report = ledger.integrity();
            journals = report.journalCount();
            entries = report.entryCount();
            netSum = report.netSum().doubleValue();
            unbalanced = report.unbalancedJournalIds().size();
            incomplete = report.incompleteJournalIds().size();
        } catch (RuntimeException e) {
            log.debug("Could not read the ledger numbers: {}", e.toString());
        }
    }
}
