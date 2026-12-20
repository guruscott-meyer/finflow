package com.finflow.transfer;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.finflow.events.AccountCredited;
import com.finflow.events.AccountDebitRejected;
import com.finflow.events.AccountDebited;
import com.finflow.events.CreditAccount;
import com.finflow.events.DebitAccount;
import com.finflow.events.FinflowMessage;
import com.finflow.events.TransferFlagged;
import com.finflow.events.TransferReversalFailed;
import com.finflow.events.TransferReversed;
import com.finflow.events.TransferStep;

/** The fraud claw-back saga (FR-F3), driven with the messages the other services would send. */
@SpringBootTest
@Import(PostgresTestConfig.class)
class TransferReversalTest {

    @Autowired
    TransferService transfers;

    @Autowired
    TransferSaga saga;

    @Autowired
    TransferRepository repo;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ObjectMapper mapper;

    private Transfer completedTransfer() {
        Transfer t = transfers.request("user-" + UUID.randomUUID(), "key-" + UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("100"), "INR").transfer();
        saga.handle(new AccountDebited(UUID.randomUUID(), Instant.now(), t.id(), TransferStep.DEBIT_SENDER,
                TransferStep.DEBIT_SENDER.operationIdFor(t.id()), t.fromAccountId(), t.amount(), new BigDecimal("900")));
        saga.handle(new AccountCredited(UUID.randomUUID(), Instant.now(), t.id(), TransferStep.CREDIT_RECEIVER,
                TransferStep.CREDIT_RECEIVER.operationIdFor(t.id()), t.toAccountId(), t.amount(), new BigDecimal("100")));
        assertThat(status(t)).isEqualTo(TransferStatus.COMPLETED);
        return t;
    }

    private Transfer pendingTransfer() {
        return transfers.request("user-" + UUID.randomUUID(), "key-" + UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("100"), "INR").transfer();
    }

    private TransferStatus status(Transfer t) {
        return repo.findById(t.id()).orElseThrow().status();
    }

    private TransferFlagged flagged(Transfer t) {
        return new TransferFlagged(UUID.randomUUID(), Instant.now(), t.id(), t.fromAccountId(), t.toAccountId(),
                t.amount(), t.currency(), t.requestedBy(), "AMOUNT_THRESHOLD");
    }

    private <T> List<T> published(Transfer t, Class<T> type) throws Exception {
        List<String> payloads = jdbc.sql("SELECT payload FROM outbox WHERE payload LIKE :p ORDER BY id")
                .param("p", "%" + t.id() + "%")
                .query(String.class).list();
        List<T> result = new ArrayList<>();
        for (String payload : payloads) {
            FinflowMessage m = mapper.readValue(payload, FinflowMessage.class);
            if (type.isInstance(m)) {
                result.add(type.cast(m));
            }
        }
        return result;
    }

    private List<DebitAccount> clawbackCommands(Transfer t) throws Exception {
        return published(t, DebitAccount.class).stream()
                .filter(d -> d.step() == TransferStep.CLAWBACK_RECEIVER).toList();
    }

    /** AC-4 */
    @Test
    void flaggedTransferIsClawedBackAndReversed() throws Exception {
        Transfer t = completedTransfer();

        saga.handle(flagged(t));
        assertThat(status(t)).isEqualTo(TransferStatus.REVERSING);
        assertThat(clawbackCommands(t)).singleElement().satisfies(d -> {
            assertThat(d.accountId()).isEqualTo(t.toAccountId());
            assertThat(d.requestedBy()).isNull();
        });

        saga.handle(new AccountDebited(UUID.randomUUID(), Instant.now(), t.id(), TransferStep.CLAWBACK_RECEIVER,
                TransferStep.CLAWBACK_RECEIVER.operationIdFor(t.id()), t.toAccountId(), t.amount(), BigDecimal.ZERO));
        assertThat(published(t, CreditAccount.class)).last().satisfies(c -> {
            assertThat(c.step()).isEqualTo(TransferStep.RETURN_TO_SENDER);
            assertThat(c.accountId()).isEqualTo(t.fromAccountId());
        });

        saga.handle(new AccountCredited(UUID.randomUUID(), Instant.now(), t.id(), TransferStep.RETURN_TO_SENDER,
                TransferStep.RETURN_TO_SENDER.operationIdFor(t.id()), t.fromAccountId(), t.amount(), new BigDecimal("1000")));
        Transfer after = repo.findById(t.id()).orElseThrow();
        assertThat(after.status()).isEqualTo(TransferStatus.REVERSED);
        assertThat(after.failureReason()).isEqualTo("AMOUNT_THRESHOLD");
        assertThat(published(t, TransferReversed.class)).singleElement()
                .satisfies(r -> assertThat(r.reason()).isEqualTo("AMOUNT_THRESHOLD"));
    }

    /** The receiver already spent the money: nothing is taken, a human has to follow up. */
    @Test
    void failedClawbackEndsInReversalFailed() throws Exception {
        Transfer t = completedTransfer();
        saga.handle(flagged(t));

        saga.handle(new AccountDebitRejected(UUID.randomUUID(), Instant.now(), t.id(),
                TransferStep.CLAWBACK_RECEIVER, t.toAccountId(), "INSUFFICIENT_FUNDS"));

        Transfer after = repo.findById(t.id()).orElseThrow();
        assertThat(after.status()).isEqualTo(TransferStatus.REVERSAL_FAILED);
        assertThat(after.failureReason()).isEqualTo("REVERSAL_INSUFFICIENT_FUNDS");
        assertThat(published(t, TransferReversalFailed.class)).hasSize(1);
        assertThat(published(t, CreditAccount.class))
                .noneMatch(c -> c.step() == TransferStep.RETURN_TO_SENDER);
    }

    @Test
    void flagForATransferThatIsNotCompletedIsIgnored() throws Exception {
        Transfer t = pendingTransfer();

        saga.handle(flagged(t));

        assertThat(status(t)).isEqualTo(TransferStatus.PENDING);
        assertThat(clawbackCommands(t)).isEmpty();
    }

    /** BR-5: the same flag delivered twice starts only one claw-back. */
    @Test
    void duplicateFlagStartsOnlyOneClawback() throws Exception {
        Transfer t = completedTransfer();
        TransferFlagged flag = flagged(t);

        saga.handle(flag);
        saga.handle(flag);

        assertThat(clawbackCommands(t)).hasSize(1);
        assertThat(status(t)).isEqualTo(TransferStatus.REVERSING);
    }
}
