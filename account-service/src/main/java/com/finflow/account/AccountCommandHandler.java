package com.finflow.account;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.finflow.events.AccountCreditRejected;
import com.finflow.events.AccountCredited;
import com.finflow.events.AccountDebitRejected;
import com.finflow.events.AccountDebited;
import com.finflow.events.CreditAccount;
import com.finflow.events.DebitAccount;
import com.finflow.events.FinflowMessage;
import com.finflow.events.OutboxWriter;
import com.finflow.events.Topics;

/**
 * Executes saga commands and answers with an event. Deliberately not one big transaction:
 * the balance change commits first, then the reply is queued. If we crash in between,
 * Kafka re-delivers the command, the idempotent apply() replays harmlessly, and the reply
 * is queued then.
 */
@Component
public class AccountCommandHandler {

    private static final Logger log = LoggerFactory.getLogger(AccountCommandHandler.class);

    private record Outcome(AccountMovement movement, String rejection) {
    }

    private final AccountService accounts;
    private final OutboxWriter outbox;

    public AccountCommandHandler(AccountService accounts, OutboxWriter outbox) {
        this.accounts = accounts;
        this.outbox = outbox;
    }

    public void handle(FinflowMessage message) {
        if (message instanceof DebitAccount command) {
            debit(command);
        } else if (message instanceof CreditAccount command) {
            credit(command);
        } else {
            log.warn("Ignoring unexpected message {} on {}", message.getClass().getSimpleName(),
                    Topics.ACCOUNT_COMMANDS);
        }
    }

    private void debit(DebitAccount c) {
        Outcome outcome = attempt(c.accountId(), c.operationId(), MovementType.DEBIT, c.amount(),
                reference(c.transferId(), c.step()), c.currency(), c.requestedBy());
        String key = c.transferId().toString();
        if (outcome.movement() != null) {
            AccountMovement m = outcome.movement();
            outbox.write(Topics.ACCOUNT_EVENTS, key, new AccountDebited(UUID.randomUUID(), Instant.now(),
                    c.transferId(), c.step(), m.operationId(), m.accountId(), m.amount(), m.balanceAfter()));
        } else {
            outbox.write(Topics.ACCOUNT_EVENTS, key, new AccountDebitRejected(UUID.randomUUID(), Instant.now(),
                    c.transferId(), c.step(), c.accountId(), outcome.rejection()));
        }
    }

    private void credit(CreditAccount c) {
        Outcome outcome = attempt(c.accountId(), c.operationId(), MovementType.CREDIT, c.amount(),
                reference(c.transferId(), c.step()), c.currency(), null);
        String key = c.transferId().toString();
        if (outcome.movement() != null) {
            AccountMovement m = outcome.movement();
            outbox.write(Topics.ACCOUNT_EVENTS, key, new AccountCredited(UUID.randomUUID(), Instant.now(),
                    c.transferId(), c.step(), m.operationId(), m.accountId(), m.amount(), m.balanceAfter()));
        } else {
            outbox.write(Topics.ACCOUNT_EVENTS, key, new AccountCreditRejected(UUID.randomUUID(), Instant.now(),
                    c.transferId(), c.step(), c.accountId(), outcome.rejection()));
        }
    }

    /** Shown on the account's statement, e.g. "transfer:<id>:CLAWBACK_RECEIVER". */
    private static String reference(UUID transferId, Enum<?> step) {
        return "transfer:" + transferId + ":" + step.name();
    }

    /** Business failures become a rejection reply; anything unexpected propagates so Kafka retries. */
    private Outcome attempt(UUID accountId, UUID operationId, MovementType type, BigDecimal amount,
                            String reference, String currency, String requiredOwnerId) {
        try {
            AccountService.MovementResult result = accounts.apply(accountId, operationId, type, amount,
                    reference, currency, requiredOwnerId);
            return new Outcome(result.movement(), null);
        } catch (AccountExceptions.InsufficientFunds e) {
            return new Outcome(null, "INSUFFICIENT_FUNDS");
        } catch (AccountExceptions.NotFound e) {
            return new Outcome(null, "ACCOUNT_NOT_FOUND");
        } catch (AccountExceptions.CurrencyMismatch e) {
            return new Outcome(null, "CURRENCY_MISMATCH");
        } catch (AccountExceptions.IdempotencyConflict e) {
            return new Outcome(null, "IDEMPOTENCY_CONFLICT");
        } catch (IllegalArgumentException e) {
            return new Outcome(null, "INVALID_REQUEST");
        }
    }
}
