package com.finflow.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.finflow.events.FinflowMessage;
import com.finflow.events.TransferCompleted;
import com.finflow.events.TransferReversed;

@SpringBootTest
@Import(PostgresTestConfig.class)
class LedgerReversalTest {

    @Autowired
    LedgerService ledger;

    @Autowired
    LedgerEventListener listener;

    @Autowired
    ObjectMapper mapper;

    private String json(FinflowMessage message) throws Exception {
        return mapper.writerFor(FinflowMessage.class).writeValueAsString(message);
    }

    /** FR-L2: a correction is a new, opposite journal; the original stays as it was. */
    @Test
    void reversalIsANewJournalThatNetsBothAccountsToZero() {
        UUID transferId = UUID.randomUUID();
        UUID from = UUID.randomUUID();
        UUID to = UUID.randomUUID();
        ledger.postTransfer(transferId, from, to, new BigDecimal("500"), "INR");

        assertThat(ledger.postReversal(transferId)).isTrue();

        List<LedgerService.JournalDetail> journals = ledger.journalsForTransfer(transferId);
        assertThat(journals).hasSize(2);
        Journal original = journals.get(0).journal();
        Journal reversal = journals.get(1).journal();
        assertThat(original.kind()).isEqualTo("TRANSFER");
        assertThat(reversal.kind()).isEqualTo("REVERSAL");
        assertThat(reversal.reversesJournalId()).isEqualTo(original.id());
        assertThat(journals).allSatisfy(j -> assertThat(j.sum()).isEqualByComparingTo("0"));

        assertThat(ledger.statement(from).netMovement()).isEqualByComparingTo("0");
        assertThat(ledger.statement(to).netMovement()).isEqualByComparingTo("0");
        assertThat(ledger.statement(from).lines()).hasSize(2);
        assertThat(ledger.integrity().balanced()).isTrue();
    }

    @Test
    void reversingTwiceRecordsItOnce() {
        UUID transferId = UUID.randomUUID();
        ledger.postTransfer(transferId, UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("50"), "INR");

        assertThat(ledger.postReversal(transferId)).isTrue();
        assertThat(ledger.postReversal(transferId)).isFalse();

        assertThat(ledger.journalsForTransfer(transferId)).hasSize(2);
    }

    @Test
    void aTransferThatWasNeverPostedCannotBeReversed() {
        assertThatThrownBy(() -> ledger.postReversal(UUID.randomUUID()))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void listenerPostsTheReversalWhenTransferReversedArrives() throws Exception {
        UUID transferId = UUID.randomUUID();
        UUID from = UUID.randomUUID();
        UUID to = UUID.randomUUID();
        BigDecimal amount = new BigDecimal("250");

        listener.onMessage(json(new TransferCompleted(UUID.randomUUID(), Instant.now(), transferId,
                from, to, amount, "INR", "alice")));
        TransferReversed reversed = new TransferReversed(UUID.randomUUID(), Instant.now(), transferId,
                from, to, amount, "INR", "alice", "AMOUNT_THRESHOLD");
        listener.onMessage(json(reversed));
        listener.onMessage(json(reversed)); // duplicate delivery

        assertThat(ledger.journalsForTransfer(transferId)).hasSize(2);
        assertThat(ledger.statement(from).netMovement()).isEqualByComparingTo("0");
    }
}
