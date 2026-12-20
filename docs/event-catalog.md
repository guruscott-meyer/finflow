# FinFlow event catalog

The contract between services. The Java records live in the `finflow-events` module (package
`com.finflow.events`); this page is the human-readable version. Change both together.

## Conventions

- **Format:** JSON. Every message has a `type` property naming the record (e.g. `"type":"DebitAccount"`),
  plus `eventId` (unique per message) and `occurredAt` (ISO-8601 UTC).
- **Commands vs events:** a *command* asks a service to do something (`DebitAccount`); an *event*
  states something that already happened (`AccountDebited`). Commands have one consumer, events can have many.
- **Delivery is at-least-once.** Any message can arrive twice, so every consumer must be idempotent (BR-5).
  Account operations use a deterministic `operationId` (see below); the saga only advances from the expected state;
  the ledger and fraud services de-duplicate on the transfer id.
- **Publishing:** services never write to Kafka directly. They save the message in their own `outbox` table in the
  same database transaction as the data change, and a background publisher forwards it to Kafka.
- **Poison messages:** a message whose handler keeps failing is retried 3 times, then moved to `<topic>.DLT`
  instead of being dropped or blocking the topic.
- **Money:** amounts are decimals with at most 4 decimal places; `currency` is a 3-letter code (BR-6).

## Topics

| Topic | Key | Purpose | Producer | Consumers |
|-------|-----|---------|----------|-----------|
| `account.commands` | `accountId` | Saga steps sent to the account service | transfer-service | account-service |
| `account.events` | `transferId` | Results of those steps | account-service | transfer-service |
| `transfer.events` | `transferId` | Outcome of a transfer | transfer-service | ledger-service, fraud-detection-service, notification-service |
| `fraud.events` | `transferId` | Risk decisions | fraud-detection-service | transfer-service, notification-service |

Messages with the same key go to the same partition and stay in order. 3 partitions each (development setting).
The ledger relies on this: `TransferCompleted` and a later `TransferReversed` for one transfer share a key, so the
original is always posted before its reversal.

## Saga steps and `operationId`

| Step | Meaning |
|------|---------|
| `DEBIT_SENDER` | Take the money from the sender |
| `CREDIT_RECEIVER` | Give it to the receiver |
| `REFUND_SENDER` | Give it back to the sender because crediting the receiver failed (compensation, FR-T4) |
| `CLAWBACK_RECEIVER` | Fraud reversal, part 1: take the money back from the receiver (FR-F3) |
| `RETURN_TO_SENDER` | Fraud reversal, part 2: give it back to the sender |

`operationId = UUID.nameUUIDFromBytes(transferId + ":" + step)`. The same transfer and step always give the same
id, so the account service applies each step at most once, however many times the command is delivered.
The step also appears in the account's movement reference, e.g. `transfer:<id>:CLAWBACK_RECEIVER`.

## Commands — `account.commands`

| Type | Fields | Notes |
|------|--------|-------|
| `DebitAccount` | `transferId`, `step`, `operationId`, `accountId`, `amount`, `currency`, `requestedBy` | If `requestedBy` is set it must be the account's owner, otherwise rejected as `ACCOUNT_NOT_FOUND`. It is `null` for `CLAWBACK_RECEIVER` (the platform acts, not the holder) |
| `CreditAccount` | `transferId`, `step`, `operationId`, `accountId`, `amount`, `currency` | Used for `CREDIT_RECEIVER`, `REFUND_SENDER` and `RETURN_TO_SENDER` |

## Events — `account.events`

| Type | Fields | Meaning |
|------|--------|---------|
| `AccountDebited` | `transferId`, `step`, `operationId`, `accountId`, `amount`, `balanceAfter` | Debit applied |
| `AccountCredited` | `transferId`, `step`, `operationId`, `accountId`, `amount`, `balanceAfter` | Credit applied |
| `AccountDebitRejected` | `transferId`, `step`, `accountId`, `reason` | Nothing was debited |
| `AccountCreditRejected` | `transferId`, `step`, `accountId`, `reason` | Nothing was credited |

Rejection `reason` values: `INSUFFICIENT_FUNDS` (BR-3), `ACCOUNT_NOT_FOUND` (also used for "not the owner"),
`CURRENCY_MISMATCH` (BR-6), `IDEMPOTENCY_CONFLICT`, `INVALID_REQUEST`.

## Events — `transfer.events`

All carry `transferId`, `fromAccountId`, `toAccountId`, `amount`, `currency`, `requestedBy`.

| Type | Extra fields | Meaning |
|------|--------------|---------|
| `TransferCompleted` | — | Sender debited and receiver credited |
| `TransferFailed` | `reason` | No net money movement (any debit was refunded). `reason` is one of the rejection reasons above |
| `TransferReversed` | `reason` | Fraud claw-back finished; both accounts restored. `reason` is the rule(s) that flagged it |
| `TransferReversalFailed` | `reason` | Claw-back could not be done, e.g. `REVERSAL_INSUFFICIENT_FUNDS` because the receiver already spent the money. Needs a human |
| `TransferStuck` | `stage`, `attempts` | The transfer has not progressed despite repeated retries (see Timeouts). `stage` is its status when it got stuck. Needs a human to look at it, though it keeps being retried |

## Events — `fraud.events`

| Type | Fields | Meaning |
|------|--------|---------|
| `TransferFlagged` | `transferId`, `fromAccountId`, `toAccountId`, `amount`, `currency`, `requestedBy`, `reason` | A completed transfer tripped one or more rules. `reason` lists them comma-separated: `AMOUNT_THRESHOLD`, `VELOCITY` |

## Transfer lifecycle

```
PENDING --AccountDebited--> DEBITED --AccountCredited--> COMPLETED --TransferFlagged--> REVERSING --AccountCredited(return)--> REVERSED
   |                           |                                                            |
   |                           +--AccountCreditRejected--> COMPENSATING                     +--AccountDebitRejected(clawback)--> REVERSAL_FAILED
   |                                                             |
   +--AccountDebitRejected--> FAILED <---AccountCredited(refund)-+
```

| Scenario | Messages (in order) | Result |
|----------|---------------------|--------|
| AC-1 happy path | `DebitAccount` → `AccountDebited` → `CreditAccount` → `AccountCredited` → `TransferCompleted` | `COMPLETED` |
| AC-3 insufficient funds | `DebitAccount` → `AccountDebitRejected(INSUFFICIENT_FUNDS)` → `TransferFailed` | `FAILED`, no money moved |
| AC-2 unreachable receiver | `DebitAccount` → `AccountDebited` → `CreditAccount` → `AccountCreditRejected(ACCOUNT_NOT_FOUND)` → `CreditAccount(REFUND_SENDER)` → `AccountCredited` → `TransferFailed` | `FAILED`, sender whole again |
| AC-4 fraud reversal | `TransferCompleted` → `TransferFlagged` → `DebitAccount(CLAWBACK_RECEIVER)` → `AccountDebited` → `CreditAccount(RETURN_TO_SENDER)` → `AccountCredited` → `TransferReversed` | `REVERSED`, both accounts restored; the ledger posts a `REVERSAL` journal |
| Receiver already spent it | … `DebitAccount(CLAWBACK_RECEIVER)` → `AccountDebitRejected` → `TransferReversalFailed` | `REVERSAL_FAILED`, nothing moved |

## Who reacts to what

| Message | Reaction |
|---------|----------|
| `TransferCompleted` | Ledger posts a balanced `TRANSFER` journal. Fraud evaluates the rules |
| `TransferFlagged` | Transfer service starts the claw-back |
| `TransferReversed` | Ledger posts a `REVERSAL` journal that mirrors the original (the original is never edited, FR-L2) |
| `TransferFailed`, `TransferReversalFailed` | No ledger entry (no net money moved) |
| `TransferCompleted`, `TransferFailed`, `TransferReversed` | Notification service tells the sender (FR-N1) |
| `TransferFlagged`, `TransferReversalFailed`, `TransferStuck` | Notification service alerts the ops team (FR-N2) |

## Notifications

The notification service consumes `transfer.events` and `fraud.events` and publishes nothing. Each event becomes at most one
notification (unique per transfer and type), so a re-delivered event does not notify twice.

| Event | Notification | Audience |
|-------|--------------|----------|
| `TransferCompleted` | `TRANSFER_COMPLETED` (info) | the sender |
| `TransferFailed` | `TRANSFER_FAILED` (warning) | the sender |
| `TransferReversed` | `TRANSFER_REVERSED` (warning) | the sender |
| `TransferFlagged` | `TRANSFER_FLAGGED` (alert) | ops only; the sender is deliberately not told |
| `TransferReversalFailed` | `TRANSFER_REVERSAL_FAILED` (alert) | ops |
| `TransferStuck` | `TRANSFER_STUCK` (alert) | ops |

The receiver is not notified: the events carry the receiving account id but not who owns it, and the notification service
cannot look that up in the account service's database.

## Timeouts

A background sweep in the transfer service looks for transfers that are waiting for an answer (`PENDING`, `DEBITED`,
`COMPENSATING`, `REVERSING`) and have not changed status for 30 seconds.

| What happens | Detail |
|--------------|--------|
| **Retry** | The command the saga is waiting on is sent again. Commands have a fixed `operationId` and the account service applies each at most once, so a repeat can never move money twice. The worst outcome is a repeated reply, which the saga ignores |
| **Back off** | Waits double between retries: 30s, 1m, 2m, 4m, then every 5 minutes |
| **Escalate** | After 5 retries without progress a `TransferStuck` event is published once, and the notification service alerts ops |
| **Keep retrying** | Retries continue at the longest interval, so the transfer finishes by itself once the problem is fixed |
| **Reset** | Any change of status counts as progress and starts the retry count again |

What the sweep deliberately **never** does is fail or refund a transfer because time has passed. When an answer is missing,
nobody knows whether the money moved. Refunding a debit that never happened creates money; abandoning one that did loses
it. Only an actual answer from the account service, or a person, ends a transfer.

The timings can be changed without code: `finflow.saga.timeout-seconds`, `base-backoff-seconds`, `max-backoff-seconds`,
`max-attempts`, `sweep-interval-ms`, and `sweeper-enabled`, as properties or environment variables such as
`FINFLOW_SAGA_TIMEOUT_SECONDS`.

## Tracing

One transfer is one trace, from the HTTP request to the last consumer. The trace does not break at the outbox because each
outbox row stores the W3C `traceparent` of whatever queued it, and the publisher sends the row inside a span that continues
that trace. Kafka then carries the trace in the message headers, and each consumer's span becomes a child of the sender's.
Spans that queue a message are tagged `transfer.id`, so a transfer's trace can be found in Jaeger by its id.

## Known gaps

- **A stuck transfer is not resolved automatically.** Retries repair lost or delayed messages, but if the account service stays
  down, the transfer stays in its status (and ops get a `TransferStuck` alert) until it recovers or a person decides what to do.
- **Stuck refund or return.** If the refund or the return to the sender is itself rejected (should not happen), the transfer
  stays `COMPENSATING` or `REVERSING` and an error is logged for manual follow-up.
- **A flagged transfer is only reversed if the receiver still has the money.** Otherwise it ends in `REVERSAL_FAILED`.
- **The amount threshold ignores currency.** v1 has no FX, so one number applies to all transfers.
- **Delivery is a log line.** Notifications are stored and served by an API, and "sent" by writing a log line. Email, SMS or push is outside v1; a real channel would implement `NotificationSender`.
- **No schema versioning.** Fine while all services are built and deployed together; revisit before independent releases.
