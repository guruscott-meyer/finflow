package com.finflow.events;

import java.time.Instant;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

/**
 * Every command and event on Kafka. The JSON carries a "type" property naming the
 * concrete record, so a consumer can read any message with one call:
 * mapper.readValue(json, FinflowMessage.class).
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(value = DebitAccount.class, name = "DebitAccount"),
        @JsonSubTypes.Type(value = CreditAccount.class, name = "CreditAccount"),
        @JsonSubTypes.Type(value = AccountDebited.class, name = "AccountDebited"),
        @JsonSubTypes.Type(value = AccountCredited.class, name = "AccountCredited"),
        @JsonSubTypes.Type(value = AccountDebitRejected.class, name = "AccountDebitRejected"),
        @JsonSubTypes.Type(value = AccountCreditRejected.class, name = "AccountCreditRejected"),
        @JsonSubTypes.Type(value = TransferCompleted.class, name = "TransferCompleted"),
        @JsonSubTypes.Type(value = TransferFailed.class, name = "TransferFailed"),
        @JsonSubTypes.Type(value = TransferFlagged.class, name = "TransferFlagged"),
        @JsonSubTypes.Type(value = TransferReversed.class, name = "TransferReversed"),
        @JsonSubTypes.Type(value = TransferReversalFailed.class, name = "TransferReversalFailed"),
        @JsonSubTypes.Type(value = TransferStuck.class, name = "TransferStuck")
})
public interface FinflowMessage {

    /** Unique per message; lets consumers de-duplicate if they need to. */
    UUID eventId();

    Instant occurredAt();

    /** Every message belongs to one transfer; it is also the business key used to find a transfer's trace. */
    UUID transferId();
}
