package com.finflow.account;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record AccountMovement(
        long id,
        UUID operationId,
        UUID accountId,
        MovementType type,
        BigDecimal amount,
        BigDecimal balanceAfter,
        String reference,
        Instant createdAt) {
}
