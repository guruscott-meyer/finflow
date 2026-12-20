package com.finflow.fraud;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.finflow.events.OutboxWriter;
import com.finflow.events.Topics;
import com.finflow.events.TransferCompleted;
import com.finflow.events.TransferFlagged;

@Service
public class FraudService {

    private final FraudRepository repo;
    private final OutboxWriter outbox;

    public FraudService(FraudRepository repo, OutboxWriter outbox) {
        this.repo = repo;
        this.outbox = outbox;
    }

    /**
     * Checks a completed transfer against the enabled rules (FR-F1, FR-F2). If any rule fires,
     * the flag and the TransferFlagged message are saved in one transaction. Re-delivery of the
     * same event is recognised and ignored (BR-5).
     *
     * @return true if the transfer was flagged by this call
     */
    @Transactional
    public boolean evaluate(TransferCompleted event) {
        boolean firstTime = repo.insertObserved(event.transferId(), event.requestedBy(),
                event.fromAccountId(), event.toAccountId(), event.amount(), event.currency(),
                event.occurredAt());
        if (!firstTime) {
            return false;
        }

        List<String> hits = new ArrayList<>();
        for (FraudRule rule : repo.findRules()) {
            if (!rule.enabled()) {
                continue;
            }
            switch (rule.code()) {
                case "AMOUNT_THRESHOLD" -> {
                    if (rule.amountThreshold() != null
                            && event.amount().compareTo(rule.amountThreshold()) >= 0) {
                        hits.add(rule.code());
                    }
                }
                case "VELOCITY" -> {
                    if (rule.maxTransfers() != null && rule.windowSeconds() != null
                            && repo.countRecent(event.requestedBy(), event.occurredAt(), rule.windowSeconds())
                                    >= rule.maxTransfers()) {
                        hits.add(rule.code());
                    }
                }
                default -> {
                }
            }
        }
        if (hits.isEmpty()) {
            return false;
        }

        String reason = String.join(",", hits);
        repo.insertFlag(event.transferId(), reason);
        outbox.write(Topics.FRAUD_EVENTS, event.transferId().toString(), new TransferFlagged(
                UUID.randomUUID(), Instant.now(), event.transferId(), event.fromAccountId(),
                event.toAccountId(), event.amount(), event.currency(), event.requestedBy(), reason));
        return true;
    }

    @Transactional(readOnly = true)
    public List<FraudRule> rules() {
        return repo.findRules();
    }

    @Transactional(readOnly = true)
    public List<FraudFlag> recentFlags() {
        return repo.recentFlags(50);
    }

    /** Changes only the values given; takes effect on the next transfer evaluated (FR-F4). Empty if no such rule. */
    @Transactional
    public Optional<FraudRule> updateRule(String code, Boolean enabled, BigDecimal amountThreshold,
                                          Integer maxTransfers, Integer windowSeconds) {
        if (amountThreshold != null && amountThreshold.signum() <= 0) {
            throw new IllegalArgumentException("amountThreshold must be positive");
        }
        if (maxTransfers != null && maxTransfers < 1) {
            throw new IllegalArgumentException("maxTransfers must be at least 1");
        }
        if (windowSeconds != null && windowSeconds < 1) {
            throw new IllegalArgumentException("windowSeconds must be at least 1");
        }
        if (repo.updateRule(code, enabled, amountThreshold, maxTransfers, windowSeconds) == 0) {
            return Optional.empty();
        }
        return repo.findRule(code);
    }
}
