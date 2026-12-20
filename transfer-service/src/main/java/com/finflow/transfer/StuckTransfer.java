package com.finflow.transfer;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** A transfer that has made no progress for a while. escalatedAt is null until ops have been alerted. */
public record StuckTransfer(UUID id, TransferStatus status, UUID fromAccountId, UUID toAccountId,
                            BigDecimal amount, String currency, String requestedBy,
                            int attempts, Instant escalatedAt) {
}
