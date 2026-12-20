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
import com.finflow.events.AccountCreditRejected;
import com.finflow.events.AccountCredited;
import com.finflow.events.AccountDebitRejected;
import com.finflow.events.AccountDebited;
import com.finflow.events.CreditAccount;
import com.finflow.events.FinflowMessage;
import com.finflow.events.TransferCompleted;
import com.finflow.events.TransferFailed;
import com.finflow.events.TransferStep;

/** Drives the saga with the replies the account service would send; no Kafka needed. */
@SpringBootTest
@Import(PostgresTestConfig.class)
class TransferSagaTest {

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

    private Transfer newTransfer() {
        return transfers.request("user-" + UUID.randomUUID(), "key-" + UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("100"), "INR").transfer();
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

    private AccountDebited debited(Transfer t) {
        return new AccountDebited(UUID.randomUUID(), Instant.now(), t.id(), TransferStep.DEBIT_SENDER,
                TransferStep.DEBIT_SENDER.operationIdFor(t.id()), t.fromAccountId(), t.amount(), new BigDecimal("900"));
    }

    private AccountCredited credited(Transfer t, TransferStep step, UUID accountId) {
        return new AccountCredited(UUID.randomUUID(), Instant.now(), t.id(), step,
                step.operationIdFor(t.id()), accountId, t.amount(), new BigDecimal("100"));
    }

    /** AC-1 */
    @Test
    void happyPathCompletesTheTransfer() throws Exception {
        Transfer t = newTransfer();
        assertThat(status(t)).isEqualTo(TransferStatus.PENDING);

        saga.handle(debited(t));
        assertThat(status(t)).isEqualTo(TransferStatus.DEBITED);
        assertThat(published(t, CreditAccount.class)).singleElement().satisfies(c -> {
            assertThat(c.step()).isEqualTo(TransferStep.CREDIT_RECEIVER);
            assertThat(c.accountId()).isEqualTo(t.toAccountId());
        });

        saga.handle(credited(t, TransferStep.CREDIT_RECEIVER, t.toAccountId()));
        assertThat(status(t)).isEqualTo(TransferStatus.COMPLETED);
        assertThat(published(t, TransferCompleted.class)).hasSize(1);
        assertThat(published(t, TransferFailed.class)).isEmpty();
    }

    /** AC-3 */
    @Test
    void insufficientFundsFailsTheTransferWithoutFurtherCommands() throws Exception {
        Transfer t = newTransfer();

        saga.handle(new AccountDebitRejected(UUID.randomUUID(), Instant.now(), t.id(),
                TransferStep.DEBIT_SENDER, t.fromAccountId(), "INSUFFICIENT_FUNDS"));

        Transfer after = repo.findById(t.id()).orElseThrow();
        assertThat(after.status()).isEqualTo(TransferStatus.FAILED);
        assertThat(after.failureReason()).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(published(t, CreditAccount.class)).isEmpty();
        assertThat(published(t, TransferFailed.class)).singleElement()
                .satisfies(f -> assertThat(f.reason()).isEqualTo("INSUFFICIENT_FUNDS"));
    }

    /** AC-2 / FR-T4 */
    @Test
    void unreachableReceiverRefundsTheSender() throws Exception {
        Transfer t = newTransfer();
        saga.handle(debited(t));

        saga.handle(new AccountCreditRejected(UUID.randomUUID(), Instant.now(), t.id(),
                TransferStep.CREDIT_RECEIVER, t.toAccountId(), "ACCOUNT_NOT_FOUND"));
        assertThat(status(t)).isEqualTo(TransferStatus.COMPENSATING);
        assertThat(published(t, CreditAccount.class)).hasSize(2)
                .last().satisfies(refund -> {
                    assertThat(refund.step()).isEqualTo(TransferStep.REFUND_SENDER);
                    assertThat(refund.accountId()).isEqualTo(t.fromAccountId());
                });

        saga.handle(credited(t, TransferStep.REFUND_SENDER, t.fromAccountId()));
        Transfer after = repo.findById(t.id()).orElseThrow();
        assertThat(after.status()).isEqualTo(TransferStatus.FAILED);
        assertThat(after.failureReason()).isEqualTo("ACCOUNT_NOT_FOUND");
        assertThat(published(t, TransferFailed.class)).hasSize(1);
        assertThat(published(t, TransferCompleted.class)).isEmpty();
    }

    /** BR-5: Kafka may deliver a reply twice; the saga must not advance twice. */
    @Test
    void duplicateRepliesAreIgnored() throws Exception {
        Transfer t = newTransfer();
        AccountDebited reply = debited(t);

        saga.handle(reply);
        saga.handle(reply);

        assertThat(status(t)).isEqualTo(TransferStatus.DEBITED);
        assertThat(published(t, CreditAccount.class)).hasSize(1);
    }

    @Test
    void repliesInTheWrongStateAreIgnored() throws Exception {
        Transfer t = newTransfer();

        saga.handle(credited(t, TransferStep.CREDIT_RECEIVER, t.toAccountId()));

        assertThat(status(t)).isEqualTo(TransferStatus.PENDING);
        assertThat(published(t, TransferCompleted.class)).isEmpty();
    }
}
