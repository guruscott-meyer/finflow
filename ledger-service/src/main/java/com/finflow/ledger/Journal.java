package com.finflow.ledger;

import java.time.Instant;
import java.util.UUID;

/** reversesJournalId is set only on REVERSAL journals. */
public record Journal(UUID id, UUID transferId, String kind, String currency,
                      UUID reversesJournalId, Instant createdAt) {
}
