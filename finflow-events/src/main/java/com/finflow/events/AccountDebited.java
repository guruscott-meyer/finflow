package com.finflow.events;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record AccountDebited(
        UUID eventId,
        Instant occurredAt,
        UUID transferId,
        TransferStep step,
        UUID operationId,
        UUID accountId,
        BigDecimal amount,
        BigDecimal balanceAfter) implements FinflowMessage {
}
