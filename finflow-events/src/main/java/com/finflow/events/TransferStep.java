package com.finflow.events;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** The legs of the transfer saga. Commands carry the step and replies echo it back. */
public enum TransferStep {
    DEBIT_SENDER,
    CREDIT_RECEIVER,
    REFUND_SENDER,
	CLAWBACK_RECEIVER,
	RETURN_TO_SENDER;

    /**
     * The same transfer + step always yields the same operation id, so a retried or
     * re-delivered command can never apply twice (BR-5).
     */
    public UUID operationIdFor(UUID transferId) {
        return UUID.nameUUIDFromBytes((transferId + ":" + name()).getBytes(StandardCharsets.UTF_8));
    }
}
