package com.finflow.ledger;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** amount is signed: negative = debit, positive = credit. */
public record LedgerEntry(long id, UUID journalId, UUID accountId, BigDecimal amount,
                          String currency, Instant createdAt) {
}
