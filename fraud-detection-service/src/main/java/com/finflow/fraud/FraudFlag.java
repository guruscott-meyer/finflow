package com.finflow.fraud;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record FraudFlag(UUID transferId, String reason, Instant flaggedAt, UUID fromAccountId,
                        UUID toAccountId, BigDecimal amount, String currency, String requestedBy) {
}
