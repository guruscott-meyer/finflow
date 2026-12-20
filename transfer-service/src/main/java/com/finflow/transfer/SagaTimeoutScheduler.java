package com.finflow.transfer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs the sweeper on a timer. Switch it off with finflow.saga.sweeper-enabled=false
 * (the tests do, and call the sweeper directly instead).
 */
@Component
@ConditionalOnProperty(name = "finflow.saga.sweeper-enabled", havingValue = "true", matchIfMissing = true)
public class SagaTimeoutScheduler {

    private static final Logger log = LoggerFactory.getLogger(SagaTimeoutScheduler.class);

    private final SagaTimeoutSweeper sweeper;

    public SagaTimeoutScheduler(SagaTimeoutSweeper sweeper) {
        this.sweeper = sweeper;
    }

    @Scheduled(fixedDelayString = "${finflow.saga.sweep-interval-ms:5000}")
    public void run() {
        try {
            sweeper.sweep();
        } catch (RuntimeException e) {
            log.warn("Saga timeout sweep failed; will try again: {}", e.toString());
        }
    }
}
