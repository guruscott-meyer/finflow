package com.finflow.events;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record DebitAccount(
        UUID eventId,
        Instant occurredAt,
        UUID transferId,
        TransferStep step,
        UUID operationId,
        UUID accountId,
        BigDecimal amount,
        String currency,
        String requestedBy) implements FinflowMessage {
}
