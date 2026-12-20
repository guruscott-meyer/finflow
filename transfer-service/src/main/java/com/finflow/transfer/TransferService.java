package com.finflow.transfer;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.finflow.events.DebitAccount;
import com.finflow.events.OutboxWriter;
import com.finflow.events.Topics;
import com.finflow.events.TransferStep;

@Service
public class TransferService {

    public record RequestResult(Transfer transfer, boolean created) {
    }

    private final TransferRepository repo;
    private final OutboxWriter outbox;
    private final TransactionTemplate tx;

    public TransferService(TransferRepository repo, OutboxWriter outbox, TransactionTemplate tx) {
        this.repo = repo;
        this.outbox = outbox;
        this.tx = tx;
    }

    /**
     * Accepts a transfer and starts the saga. The same (requester, idempotencyKey) always
     * maps to the same transfer, so a client that retries after a timeout cannot move money twice.
     */
    public RequestResult request(String requestedBy, String idempotencyKey, UUID from, UUID to,
                                 BigDecimal amount, String currency) {
        if (from.equals(to)) {
            throw new IllegalArgumentException("Sender and receiver must be different accounts");
        }
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 100) {
            throw new IllegalArgumentException("Idempotency-Key must be 1 to 100 characters");
        }

        var existing = repo.findByRequesterAndKey(requestedBy, idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), from, to, amount, currency);
        }
        try {
            Transfer created = tx.execute(status -> create(requestedBy, idempotencyKey, from, to, amount, currency));
            return new RequestResult(created, true);
        } catch (DuplicateKeyException e) {
            // A concurrent request with the same key won the race.
            Transfer winner = repo.findByRequesterAndKey(requestedBy, idempotencyKey).orElseThrow();
            return replay(winner, from, to, amount, currency);
        }
    }

    private RequestResult replay(Transfer t, UUID from, UUID to, BigDecimal amount, String currency) {
        boolean same = t.fromAccountId().equals(from)
                && t.toAccountId().equals(to)
                && t.amount().compareTo(amount) == 0
                && t.currency().equals(currency);
        if (!same) {
            throw new TransferExceptions.IdempotencyConflict(t.idempotencyKey());
        }
        return new RequestResult(t, false);
    }

    /** One transaction: the transfer row and the first saga command are saved together. */
    private Transfer create(String requestedBy, String idempotencyKey, UUID from, UUID to,
                            BigDecimal amount, String currency) {
        UUID id = UUID.randomUUID();
        repo.insert(id, idempotencyKey, requestedBy, from, to, amount, currency);
        outbox.write(Topics.ACCOUNT_COMMANDS, from.toString(), new DebitAccount(
                UUID.randomUUID(), Instant.now(), id, TransferStep.DEBIT_SENDER,
                TransferStep.DEBIT_SENDER.operationIdFor(id), from, amount, currency, requestedBy));
        return repo.findById(id).orElseThrow();
    }

    /** Requesters see their own transfers; privileged callers (ops) see any. Others get "not found". */
    @Transactional(readOnly = true)
    public Transfer getVisible(UUID id, String callerId, boolean privileged) {
        Transfer t = repo.findById(id).orElseThrow(() -> new TransferExceptions.NotFound(id));
        if (!privileged && !t.requestedBy().equals(callerId)) {
            throw new TransferExceptions.NotFound(id);
        }
        return t;
    }
}
