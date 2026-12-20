package com.finflow.transfer;

import java.util.UUID;

public final class TransferExceptions {

    private TransferExceptions() {
    }

    public static class NotFound extends RuntimeException {
        public NotFound(UUID id) {
            super("Transfer " + id + " not found");
        }
    }

    public static class IdempotencyConflict extends RuntimeException {
        public IdempotencyConflict(String key) {
            super("Idempotency-Key '" + key + "' was already used with a different request");
        }
    }
}
