package com.finflow.events;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * A transfer has not progressed despite repeated retries and needs a person to look at it.
 * stage is the transfer's status when it got stuck (e.g. PENDING, DEBITED).
 */
public record TransferStuck(
        UUID eventId,
        Instant occurredAt,
        UUID transferId,
        UUID fromAccountId,
        UUID toAccountId,
        BigDecimal amount,
        String currency,
        String requestedBy,
        String stage,
        int attempts) implements FinflowMessage {
}
