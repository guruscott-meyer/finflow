package com.finflow.events;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record TransferReversalFailed(
        UUID eventId,
        Instant occurredAt,
        UUID transferId,
        UUID fromAccountId,
        UUID toAccountId,
        BigDecimal amount,
        String currency,
        String requestedBy,
        String reason) implements FinflowMessage {
}
