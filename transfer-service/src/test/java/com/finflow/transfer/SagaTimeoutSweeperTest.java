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
import com.finflow.events.AccountCreditRejected;
import com.finflow.events.AccountDebited;
import com.finflow.events.CreditAccount;
import com.finflow.events.DebitAccount;
import com.finflow.events.FinflowMessage;
import com.finflow.events.TransferFlagged;
import com.finflow.events.TransferStep;
import com.finflow.events.TransferStuck;

/**
 * Time is controlled by editing the transfer's timestamps in the database, so no test has to wait.
 * The timer is off; the sweeper is called directly.
 */
@SpringBootTest(properties = {"finflow.saga.sweeper-enabled=false", "finflow.saga.max-attempts=3"})
@Import(PostgresTestConfig.class)
class SagaTimeoutSweeperTest {

    @Autowired
    TransferService transfers;

    @Autowired
    TransferSaga saga;

    @Autowired
    SagaTimeoutSweeper sweeper;

    @Autowired
    TransferRepository repo;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ObjectMapper mapper;

    private Transfer newTransfer() {
        return transfers.request("user-" + UUID.randomUUID(), "key-" + UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("100"), "INR").transfer();
    }

    /** Pretends the transfer has been waiting for ten minutes. */
    private void makeOld(Transfer t) {
        jdbc.sql("UPDATE transfers SET updated_at = now() - interval '10 minutes' WHERE id = :id")
                .param("id", t.id()).update();
    }

    /** Pretends the last retry was an hour ago, so the next one is due. */
    private void makeRetryDue(Transfer t) {
        jdbc.sql("UPDATE transfers SET last_attempt_at = now() - interval '1 hour' WHERE id = :id")
                .param("id", t.id()).update();
    }

    private int attempts(Transfer t) {
        return jdbc.sql("SELECT attempts FROM transfers WHERE id = :id").param("id", t.id())
                .query(Integer.class).single();
    }

    private boolean escalated(Transfer t) {
        return jdbc.sql("SELECT escalated_at IS NOT NULL FROM transfers WHERE id = :id").param("id", t.id())
                .query(Boolean.class).single();
    }

    private TransferStatus status(Transfer t) {
        return repo.findById(t.id()).orElseThrow().status();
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

    private List<DebitAccount> debits(Transfer t, TransferStep step) throws Exception {
        return published(t, DebitAccount.class).stream().filter(d -> d.step() == step).toList();
    }

    private List<CreditAccount> credits(Transfer t, TransferStep step) throws Exception {
        return published(t, CreditAccount.class).stream().filter(c -> c.step() == step).toList();
    }

    private AccountDebited senderDebited(Transfer t) {
        return new AccountDebited(UUID.randomUUID(), Instant.now(), t.id(), TransferStep.DEBIT_SENDER,
                TransferStep.DEBIT_SENDER.operationIdFor(t.id()), t.fromAccountId(), t.amount(), new BigDecimal("900"));
    }

    private AccountCredited credited(Transfer t, TransferStep step, UUID accountId) {
        return new AccountCredited(UUID.randomUUID(), Instant.now(), t.id(), step, step.operationIdFor(t.id()),
                accountId, t.amount(), new BigDecimal("100"));
    }

    @Test
    void aFreshTransferIsLeftAlone() throws Exception {
        Transfer t = newTransfer();

        sweeper.sweep();

        assertThat(debits(t, TransferStep.DEBIT_SENDER)).hasSize(1);
        assertThat(attempts(t)).isZero();
    }

    @Test
    void aStalledPendingTransferGetsTheSameDebitAgain() throws Exception {
        Transfer t = newTransfer();
        makeOld(t);

        sweeper.sweep();

        List<DebitAccount> debits = debits(t, TransferStep.DEBIT_SENDER);
        assertThat(debits).hasSize(2);
        assertThat(debits.get(1).operationId()).isEqualTo(debits.get(0).operationId());
        assertThat(debits.get(1).requestedBy()).isEqualTo(t.requestedBy());
        assertThat(attempts(t)).isEqualTo(1);
        assertThat(status(t)).isEqualTo(TransferStatus.PENDING);
    }

    @Test
    void retriesBackOffInsteadOfRepeatingEverySweep() throws Exception {
        Transfer t = newTransfer();
        makeOld(t);

        sweeper.sweep();
        sweeper.sweep(); // straight away: not due yet
        assertThat(debits(t, TransferStep.DEBIT_SENDER)).hasSize(2);

        makeRetryDue(t);
        sweeper.sweep();
        assertThat(debits(t, TransferStep.DEBIT_SENDER)).hasSize(3);
        assertThat(attempts(t)).isEqualTo(2);
    }

    @Test
    void aStalledDebitedTransferGetsTheCreditAgain() throws Exception {
        Transfer t = newTransfer();
        saga.handle(senderDebited(t));
        assertThat(status(t)).isEqualTo(TransferStatus.DEBITED);
        makeOld(t);

        sweeper.sweep();

        List<CreditAccount> credits = credits(t, TransferStep.CREDIT_RECEIVER);
        assertThat(credits).hasSize(2);
        assertThat(credits.get(1).operationId()).isEqualTo(credits.get(0).operationId());
        assertThat(credits.get(1).accountId()).isEqualTo(t.toAccountId());
    }

    @Test
    void aStalledRefundIsRepeated() throws Exception {
        Transfer t = newTransfer();
        saga.handle(senderDebited(t));
        saga.handle(new AccountCreditRejected(UUID.randomUUID(), Instant.now(), t.id(),
                TransferStep.CREDIT_RECEIVER, t.toAccountId(), "ACCOUNT_NOT_FOUND"));
        assertThat(status(t)).isEqualTo(TransferStatus.COMPENSATING);
        makeOld(t);

        sweeper.sweep();

        List<CreditAccount> refunds = credits(t, TransferStep.REFUND_SENDER);
        assertThat(refunds).hasSize(2);
        assertThat(refunds.get(1).accountId()).isEqualTo(t.fromAccountId());
    }

    @Test
    void aStalledClawbackIsRepeated() throws Exception {
        Transfer t = newTransfer();
        saga.handle(senderDebited(t));
        saga.handle(credited(t, TransferStep.CREDIT_RECEIVER, t.toAccountId()));
        saga.handle(new TransferFlagged(UUID.randomUUID(), Instant.now(), t.id(), t.fromAccountId(), t.toAccountId(),
                t.amount(), t.currency(), t.requestedBy(), "AMOUNT_THRESHOLD"));
        assertThat(status(t)).isEqualTo(TransferStatus.REVERSING);
        makeOld(t);

        sweeper.sweep();

        List<DebitAccount> clawbacks = debits(t, TransferStep.CLAWBACK_RECEIVER);
        assertThat(clawbacks).hasSize(2);
        assertThat(clawbacks.get(1).accountId()).isEqualTo(t.toAccountId());
        assertThat(clawbacks.get(1).requestedBy()).isNull();
    }

    @Test
    void finishedTransfersAreNeverRetried() throws Exception {
        Transfer t = newTransfer();
        saga.handle(senderDebited(t));
        saga.handle(credited(t, TransferStep.CREDIT_RECEIVER, t.toAccountId()));
        assertThat(status(t)).isEqualTo(TransferStatus.COMPLETED);
        makeOld(t);

        sweeper.sweep();

        assertThat(credits(t, TransferStep.CREDIT_RECEIVER)).hasSize(1);
        assertThat(debits(t, TransferStep.DEBIT_SENDER)).hasSize(1);
        assertThat(attempts(t)).isZero();
    }

    @Test
    void aTransferThatKeepsStallingIsEscalatedExactlyOnce() throws Exception {
        Transfer t = newTransfer();
        makeOld(t);

        sweeper.sweep();
        for (int i = 2; i <= 3; i++) {
            makeRetryDue(t);
            sweeper.sweep();
        }
        assertThat(attempts(t)).isEqualTo(3);
        assertThat(published(t, TransferStuck.class)).isEmpty();

        makeRetryDue(t);
        sweeper.sweep();
        assertThat(escalated(t)).isTrue();
        assertThat(published(t, TransferStuck.class)).singleElement().satisfies(stuck -> {
            assertThat(stuck.stage()).isEqualTo("PENDING");
            assertThat(stuck.attempts()).isEqualTo(3);
            assertThat(stuck.requestedBy()).isEqualTo(t.requestedBy());
        });

        makeRetryDue(t);
        sweeper.sweep();
        assertThat(published(t, TransferStuck.class)).hasSize(1);
        assertThat(debits(t, TransferStep.DEBIT_SENDER).size()).isGreaterThan(4);
    }

    @Test
    void progressStartsTheRetryCountAgain() throws Exception {
        Transfer t = newTransfer();
        makeOld(t);
        sweeper.sweep();
        assertThat(attempts(t)).isEqualTo(1);

        saga.handle(senderDebited(t));

        assertThat(status(t)).isEqualTo(TransferStatus.DEBITED);
        assertThat(attempts(t)).isZero();
    }

    /** A late answer must still be accepted after ops were alerted: escalation never fails the transfer. */
    @Test
    void aLateReplyStillWorksAfterEscalation() throws Exception {
        Transfer t = newTransfer();
        makeOld(t);
        sweeper.sweep();
        for (int i = 2; i <= 4; i++) {
            makeRetryDue(t);
            sweeper.sweep();
        }
        assertThat(escalated(t)).isTrue();
        assertThat(status(t)).isEqualTo(TransferStatus.PENDING);

        saga.handle(senderDebited(t));
        saga.handle(credited(t, TransferStep.CREDIT_RECEIVER, t.toAccountId()));

        assertThat(status(t)).isEqualTo(TransferStatus.COMPLETED);
    }
}
