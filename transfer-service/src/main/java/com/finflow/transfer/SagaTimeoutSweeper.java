package com.finflow.transfer;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.finflow.events.CreditAccount;
import com.finflow.events.DebitAccount;
import com.finflow.events.OutboxWriter;
import com.finflow.events.Topics;
import com.finflow.events.TransferStep;
import com.finflow.events.TransferStuck;

/**
 * Finds transfers whose saga has stopped moving and nudges them.
 *
 * <p>What it does: if a transfer has waited too long for an answer, it sends the same command again.
 * Commands carry a fixed operation id and the account service applies each one at most once, so
 * repeating a command is always safe: the worst case is a repeated reply, which the saga ignores.
 * This repairs lost or parked messages without any risk of moving money twice. Retries back off
 * (30s, 1m, 2m, ... capped), and after {@code max-attempts} the transfer is escalated once: a
 * TransferStuck event alerts the operations team.
 *
 * <p>What it deliberately never does: fail or refund a transfer just because time has passed. When an
 * answer is missing we do not know whether the money moved, so guessing could lose or create money.
 * Only a real answer from the account service, or a person, ends the transfer. Retries continue
 * (at the longest interval) so that it recovers by itself once the problem is fixed.
 */
@Service
public class SagaTimeoutSweeper {

    private static final Logger log = LoggerFactory.getLogger(SagaTimeoutSweeper.class);

    private final SagaTimeoutRepository repo;
    private final OutboxWriter outbox;
    private final long timeoutSeconds;
    private final long baseBackoffSeconds;
    private final long maxBackoffSeconds;
    private final int maxAttempts;

    public SagaTimeoutSweeper(SagaTimeoutRepository repo, OutboxWriter outbox,
                              @Value("${finflow.saga.timeout-seconds:30}") long timeoutSeconds,
                              @Value("${finflow.saga.base-backoff-seconds:30}") long baseBackoffSeconds,
                              @Value("${finflow.saga.max-backoff-seconds:300}") long maxBackoffSeconds,
                              @Value("${finflow.saga.max-attempts:5}") int maxAttempts) {
        this.repo = repo;
        this.outbox = outbox;
        this.timeoutSeconds = timeoutSeconds;
        this.baseBackoffSeconds = baseBackoffSeconds;
        this.maxBackoffSeconds = maxBackoffSeconds;
        this.maxAttempts = maxAttempts;
    }

    /** @return how many transfers were retried in this pass */
    @Transactional
    public int sweep() {
        List<StuckTransfer> due = repo.findDue(timeoutSeconds, baseBackoffSeconds, maxBackoffSeconds);
        for (StuckTransfer t : due) {
            if (t.attempts() >= maxAttempts && t.escalatedAt() == null) {
                escalate(t);
            }
            log.warn("Transfer {} has been {} for over {}s; retrying (attempt {})",
                    t.id(), t.status(), timeoutSeconds, t.attempts() + 1);
            resend(t);
            repo.recordAttempt(t.id());
        }
        return due.size();
    }

    private void escalate(StuckTransfer t) {
        repo.markEscalated(t.id());
        outbox.write(Topics.TRANSFER_EVENTS, t.id().toString(), new TransferStuck(
                UUID.randomUUID(), Instant.now(), t.id(), t.fromAccountId(), t.toAccountId(),
                t.amount(), t.currency(), t.requestedBy(), t.status().name(), t.attempts()));
        log.error("Transfer {} is stuck in {} after {} retries; ops have been alerted",
                t.id(), t.status(), t.attempts());
    }

    /** Sends again the command the saga is currently waiting on. */
    private void resend(StuckTransfer t) {
        switch (t.status()) {
            case PENDING -> outbox.write(Topics.ACCOUNT_COMMANDS, t.fromAccountId().toString(), new DebitAccount(
                    UUID.randomUUID(), Instant.now(), t.id(), TransferStep.DEBIT_SENDER,
                    TransferStep.DEBIT_SENDER.operationIdFor(t.id()), t.fromAccountId(),
                    t.amount(), t.currency(), t.requestedBy()));
            case DEBITED -> outbox.write(Topics.ACCOUNT_COMMANDS, t.toAccountId().toString(), new CreditAccount(
                    UUID.randomUUID(), Instant.now(), t.id(), TransferStep.CREDIT_RECEIVER,
                    TransferStep.CREDIT_RECEIVER.operationIdFor(t.id()), t.toAccountId(),
                    t.amount(), t.currency()));
            case COMPENSATING -> outbox.write(Topics.ACCOUNT_COMMANDS, t.fromAccountId().toString(), new CreditAccount(
                    UUID.randomUUID(), Instant.now(), t.id(), TransferStep.REFUND_SENDER,
                    TransferStep.REFUND_SENDER.operationIdFor(t.id()), t.fromAccountId(),
                    t.amount(), t.currency()));
            // The claw-back has two legs. Repeating the first is enough: if it already happened the account
            // service replays its answer, and the saga then queues the second leg again.
            case REVERSING -> outbox.write(Topics.ACCOUNT_COMMANDS, t.toAccountId().toString(), new DebitAccount(
                    UUID.randomUUID(), Instant.now(), t.id(), TransferStep.CLAWBACK_RECEIVER,
                    TransferStep.CLAWBACK_RECEIVER.operationIdFor(t.id()), t.toAccountId(),
                    t.amount(), t.currency(), null));
            default -> {
            }
        }
    }
}
