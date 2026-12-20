package com.finflow.events;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record AccountCredited(
        UUID eventId,
        Instant occurredAt,
        UUID transferId,
        TransferStep step,
        UUID operationId,
        UUID accountId,
        BigDecimal amount,
        BigDecimal balanceAfter) implements FinflowMessage {
}
