package com.finflow.ledger;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record StatementLine(long entryId, UUID journalId, UUID transferId, String kind,
                            BigDecimal amount, String currency, Instant createdAt) {
}
