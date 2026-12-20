package com.finflow.account;

import java.util.UUID;

public final class AccountExceptions {

    private AccountExceptions() {
    }

    public static class NotFound extends RuntimeException {
        public NotFound(UUID accountId) {
            super("Account " + accountId + " not found");
        }
    }

    public static class InsufficientFunds extends RuntimeException {
        public InsufficientFunds(UUID accountId) {
            super("Insufficient funds in account " + accountId);
        }
    }

    public static class IdempotencyConflict extends RuntimeException {
        public IdempotencyConflict(UUID operationId) {
            super("Operation " + operationId + " was already used for a different request");
        }
    }

    public static class CurrencyMismatch extends RuntimeException {
        public CurrencyMismatch(UUID accountId) {
            super("Currency does not match account " + accountId);
        }
    }
}
