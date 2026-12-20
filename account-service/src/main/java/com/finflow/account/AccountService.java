package com.finflow.account;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountService {

    public record MovementResult(AccountMovement movement, boolean replayed) {
    }

    public record Statement(Account account, BigDecimal reconstructedBalance, List<AccountMovement> movements) {
    }

    private final AccountRepository repo;

    public AccountService(AccountRepository repo) {
        this.repo = repo;
    }

    @Transactional
    public Account open(String ownerId, String ownerName, BigDecimal openingBalance, String currency) {
        UUID id = UUID.randomUUID();
        repo.insertAccount(id, ownerId, ownerName, currency, openingBalance);
        repo.insertMovement(UUID.randomUUID(), id, MovementType.OPENING,
                openingBalance, openingBalance, "opening");
        return repo.findById(id).orElseThrow();
    }

    /** Owners see their own accounts; privileged callers (ops) see any. Others get "not found". */
    @Transactional(readOnly = true)
    public Account getVisible(UUID id, String callerId, boolean privileged) {
        Account account = repo.findById(id).orElseThrow(() -> new AccountExceptions.NotFound(id));
        if (!privileged && !account.ownerId().equals(callerId)) {
            throw new AccountExceptions.NotFound(id);
        }
        return account;
    }

    @Transactional(readOnly = true)
    public List<Account> listOwnedBy(String ownerId) {
        return repo.findByOwner(ownerId);
    }

    @Transactional(readOnly = true)
    public Statement statement(UUID id, String callerId, boolean privileged) {
        Account account = getVisible(id, callerId, privileged);
        return new Statement(account, repo.reconstructedBalance(id), repo.findMovements(id));
    }

    @Transactional
    public MovementResult apply(UUID accountId, UUID operationId, MovementType type,
                                BigDecimal amount, String reference) {
        return apply(accountId, operationId, type, amount, reference, null, null);
    }

    /**
     * Applies a debit or credit exactly once per operationId (BR-5), never letting the
     * balance go below zero (BR-3). The account row is locked first, so concurrent
     * operations on one account are processed one at a time.
     *
     * @param expectedCurrency if not null, must equal the account's currency (BR-6)
     * @param requiredOwnerId  if not null, must be the account's owner; otherwise the account
     *                         is reported as not found
     */
    @Transactional
    public MovementResult apply(UUID accountId, UUID operationId, MovementType type,
                                BigDecimal amount, String reference,
                                String expectedCurrency, String requiredOwnerId) {
        if (type == MovementType.OPENING) {
            throw new IllegalArgumentException("OPENING movements are created only when an account is opened");
        }
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalArgumentException("Amount must be positive");
        }

        Account account = repo.findByIdForUpdate(accountId)
                .orElseThrow(() -> new AccountExceptions.NotFound(accountId));
        if (requiredOwnerId != null && !account.ownerId().equals(requiredOwnerId)) {
            throw new AccountExceptions.NotFound(accountId);
        }
        if (expectedCurrency != null && !account.currency().equals(expectedCurrency)) {
            throw new AccountExceptions.CurrencyMismatch(accountId);
        }

        var existing = repo.findMovementByOperationId(operationId);
        if (existing.isPresent()) {
            AccountMovement m = existing.get();
            boolean sameRequest = m.accountId().equals(accountId)
                    && m.type() == type
                    && m.amount().compareTo(amount) == 0;
            if (!sameRequest) {
                throw new AccountExceptions.IdempotencyConflict(operationId);
            }
            return new MovementResult(m, true);
        }

        BigDecimal newBalance = type == MovementType.DEBIT
                ? account.balance().subtract(amount)
                : account.balance().add(amount);
        if (newBalance.signum() < 0) {
            throw new AccountExceptions.InsufficientFunds(accountId);
        }

        repo.updateBalance(accountId, newBalance);
        repo.insertMovement(operationId, accountId, type, amount, newBalance,
                reference == null ? "" : reference);
        AccountMovement saved = repo.findMovementByOperationId(operationId).orElseThrow();
        return new MovementResult(saved, false);
    }
}
