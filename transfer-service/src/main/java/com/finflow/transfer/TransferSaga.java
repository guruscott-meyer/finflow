package com.finflow.transfer;

import java.time.Instant;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.finflow.events.AccountCreditRejected;
import com.finflow.events.AccountCredited;
import com.finflow.events.AccountDebitRejected;
import com.finflow.events.AccountDebited;
import com.finflow.events.CreditAccount;
import com.finflow.events.DebitAccount;
import com.finflow.events.FinflowMessage;
import com.finflow.events.OutboxWriter;
import com.finflow.events.Topics;
import com.finflow.events.TransferCompleted;
import com.finflow.events.TransferFailed;
import com.finflow.events.TransferFlagged;
import com.finflow.events.TransferReversalFailed;
import com.finflow.events.TransferReversed;
import com.finflow.events.TransferStep;

/**
 * The transfer saga, driven by replies from the account service and decisions from fraud.
 *
 * <pre>
 * PENDING --debited--> DEBITED --credited--> COMPLETED --flagged--> REVERSING --returned--> REVERSED
 *    |                    |                                             |
 *    |                    +--credit rejected--> COMPENSATING            +--claw-back rejected--> REVERSAL_FAILED
 *    |                                              |
 *    +--debit rejected--> FAILED  <--refunded-------+
 * </pre>
 *
 * Every transition only fires from the expected state, so a re-delivered or out-of-order
 * message is ignored instead of applied twice. Each handler runs in one transaction that
 * also queues the next command or the outcome event in the outbox.
 */
@Service
public class TransferSaga {

    private static final Logger log = LoggerFactory.getLogger(TransferSaga.class);

    private final TransferRepository repo;
    private final OutboxWriter outbox;

    public TransferSaga(TransferRepository repo, OutboxWriter outbox) {
        this.repo = repo;
        this.outbox = outbox;
    }

    @Transactional
    public void handle(FinflowMessage message) {
        switch (message) {
            case AccountDebited e when e.step() == TransferStep.DEBIT_SENDER -> onSenderDebited(e);
            case AccountDebitRejected e when e.step() == TransferStep.DEBIT_SENDER -> onDebitRejected(e);
            case AccountCredited e when e.step() == TransferStep.CREDIT_RECEIVER -> onReceiverCredited(e);
            case AccountCreditRejected e when e.step() == TransferStep.CREDIT_RECEIVER -> onCreditRejected(e);
            case AccountCredited e when e.step() == TransferStep.REFUND_SENDER -> onRefunded(e);
            case AccountCreditRejected e when e.step() == TransferStep.REFUND_SENDER -> onRefundRejected(e);
            case TransferFlagged e -> onFlagged(e);
            case AccountDebited e when e.step() == TransferStep.CLAWBACK_RECEIVER -> onClawedBack(e);
            case AccountDebitRejected e when e.step() == TransferStep.CLAWBACK_RECEIVER -> onClawbackRejected(e);
            case AccountCredited e when e.step() == TransferStep.RETURN_TO_SENDER -> onReversed(e);
            case AccountCreditRejected e when e.step() == TransferStep.RETURN_TO_SENDER -> onReturnRejected(e);
            default -> log.debug("Ignoring {}", message.getClass().getSimpleName());
        }
    }

    // ---- the transfer itself ------------------------------------------------------------

    private void onSenderDebited(AccountDebited e) {
        Transfer t = lock(e.transferId());
        if (t == null || t.status() != TransferStatus.PENDING) {
            return;
        }
        repo.updateStatus(t.id(), TransferStatus.DEBITED, null);
        outbox.write(Topics.ACCOUNT_COMMANDS, t.toAccountId().toString(), new CreditAccount(
                UUID.randomUUID(), Instant.now(), t.id(), TransferStep.CREDIT_RECEIVER,
                TransferStep.CREDIT_RECEIVER.operationIdFor(t.id()), t.toAccountId(), t.amount(), t.currency()));
    }

    private void onDebitRejected(AccountDebitRejected e) {
        Transfer t = lock(e.transferId());
        if (t == null || t.status() != TransferStatus.PENDING) {
            return;
        }
        repo.updateStatus(t.id(), TransferStatus.FAILED, e.reason());
        publishFailed(t, e.reason());
    }

    private void onReceiverCredited(AccountCredited e) {
        Transfer t = lock(e.transferId());
        if (t == null || t.status() != TransferStatus.DEBITED) {
            return;
        }
        repo.updateStatus(t.id(), TransferStatus.COMPLETED, null);
        outbox.write(Topics.TRANSFER_EVENTS, t.id().toString(), new TransferCompleted(
                UUID.randomUUID(), Instant.now(), t.id(), t.fromAccountId(), t.toAccountId(),
                t.amount(), t.currency(), t.requestedBy()));
    }

    /** The receiver could not be credited: give the sender's money back (FR-T4). */
    private void onCreditRejected(AccountCreditRejected e) {
        Transfer t = lock(e.transferId());
        if (t == null || t.status() != TransferStatus.DEBITED) {
            return;
        }
        repo.updateStatus(t.id(), TransferStatus.COMPENSATING, e.reason());
        outbox.write(Topics.ACCOUNT_COMMANDS, t.fromAccountId().toString(), new CreditAccount(
                UUID.randomUUID(), Instant.now(), t.id(), TransferStep.REFUND_SENDER,
                TransferStep.REFUND_SENDER.operationIdFor(t.id()), t.fromAccountId(), t.amount(), t.currency()));
    }

    private void onRefunded(AccountCredited e) {
        Transfer t = lock(e.transferId());
        if (t == null || t.status() != TransferStatus.COMPENSATING) {
            return;
        }
        repo.updateStatus(t.id(), TransferStatus.FAILED, t.failureReason());
        publishFailed(t, t.failureReason());
    }

    /** Should not happen (the sender's account exists); the transfer stays COMPENSATING for a human. */
    private void onRefundRejected(AccountCreditRejected e) {
        log.error("REFUND REJECTED for transfer {}: {}. Money is held; manual intervention needed.",
                e.transferId(), e.reason());
    }

    // ---- fraud claw-back (FR-F3) --------------------------------------------------------

    /** Fraud flagged a completed transfer: take the money back from the receiver first. */
    private void onFlagged(TransferFlagged e) {
        Transfer t = lock(e.transferId());
        if (t == null || t.status() != TransferStatus.COMPLETED) {
            return;
        }
        repo.updateStatus(t.id(), TransferStatus.REVERSING, e.reason());
        // No owner check: this is the platform acting, not the account holder.
        outbox.write(Topics.ACCOUNT_COMMANDS, t.toAccountId().toString(), new DebitAccount(
                UUID.randomUUID(), Instant.now(), t.id(), TransferStep.CLAWBACK_RECEIVER,
                TransferStep.CLAWBACK_RECEIVER.operationIdFor(t.id()), t.toAccountId(),
                t.amount(), t.currency(), null));
    }

    private void onClawedBack(AccountDebited e) {
        Transfer t = lock(e.transferId());
        if (t == null || t.status() != TransferStatus.REVERSING) {
            return;
        }
        outbox.write(Topics.ACCOUNT_COMMANDS, t.fromAccountId().toString(), new CreditAccount(
                UUID.randomUUID(), Instant.now(), t.id(), TransferStep.RETURN_TO_SENDER,
                TransferStep.RETURN_TO_SENDER.operationIdFor(t.id()), t.fromAccountId(),
                t.amount(), t.currency()));
    }

    /** Typically the receiver already spent the money. Nothing was taken, so there is nothing to undo. */
    private void onClawbackRejected(AccountDebitRejected e) {
        Transfer t = lock(e.transferId());
        if (t == null || t.status() != TransferStatus.REVERSING) {
            return;
        }
        String reason = "REVERSAL_" + e.reason();
        repo.updateStatus(t.id(), TransferStatus.REVERSAL_FAILED, reason);
        outbox.write(Topics.TRANSFER_EVENTS, t.id().toString(), new TransferReversalFailed(
                UUID.randomUUID(), Instant.now(), t.id(), t.fromAccountId(), t.toAccountId(),
                t.amount(), t.currency(), t.requestedBy(), reason));
    }

    private void onReversed(AccountCredited e) {
        Transfer t = lock(e.transferId());
        if (t == null || t.status() != TransferStatus.REVERSING) {
            return;
        }
        // failure_reason keeps the fraud rule that triggered the reversal.
        repo.updateStatus(t.id(), TransferStatus.REVERSED, t.failureReason());
        outbox.write(Topics.TRANSFER_EVENTS, t.id().toString(), new TransferReversed(
                UUID.randomUUID(), Instant.now(), t.id(), t.fromAccountId(), t.toAccountId(),
                t.amount(), t.currency(), t.requestedBy(), t.failureReason()));
    }

    /** Should not happen; the money was taken from the receiver but could not be returned. */
    private void onReturnRejected(AccountCreditRejected e) {
        log.error("RETURN TO SENDER REJECTED for transfer {}: {}. Money is held; manual intervention needed.",
                e.transferId(), e.reason());
    }

    // ---- helpers ------------------------------------------------------------------------

    private void publishFailed(Transfer t, String reason) {
        outbox.write(Topics.TRANSFER_EVENTS, t.id().toString(), new TransferFailed(
                UUID.randomUUID(), Instant.now(), t.id(), t.fromAccountId(), t.toAccountId(),
                t.amount(), t.currency(), t.requestedBy(), reason));
    }

    private Transfer lock(UUID transferId) {
        return repo.findByIdForUpdate(transferId).orElseGet(() -> {
            log.warn("Reply for unknown transfer {}", transferId);
            return null;
        });
    }
}
