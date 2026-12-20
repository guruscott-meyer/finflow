package com.finflow.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@Import(PostgresTestConfig.class)
class LedgerServiceTest {

    @Autowired
    LedgerService ledger;

    @Autowired
    LedgerRepository repo;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    JdbcClient jdbc;

    /** FR-L1, BR-2 */
    @Test
    void postingATransferCreatesABalancedJournal() {
        UUID transferId = UUID.randomUUID();
        UUID from = UUID.randomUUID();
        UUID to = UUID.randomUUID();

        assertThat(ledger.postTransfer(transferId, from, to, new BigDecimal("100"), "INR")).isTrue();

        List<LedgerService.JournalDetail> journals = ledger.journalsForTransfer(transferId);
        assertThat(journals).hasSize(1);
        LedgerService.JournalDetail journal = journals.get(0);
        assertThat(journal.sum()).isEqualByComparingTo("0");
        assertThat(journal.entries()).extracting(LedgerEntry::accountId).containsExactlyInAnyOrder(from, to);
        assertThat(ledger.statement(from).netMovement()).isEqualByComparingTo("-100");
        assertThat(ledger.statement(to).netMovement()).isEqualByComparingTo("100");
    }

    /** BR-5: Kafka may deliver the same event twice; the transfer is recorded once. */
    @Test
    void postingTheSameTransferTwiceRecordsItOnce() {
        UUID transferId = UUID.randomUUID();
        UUID from = UUID.randomUUID();
        UUID to = UUID.randomUUID();

        assertThat(ledger.postTransfer(transferId, from, to, new BigDecimal("40"), "INR")).isTrue();
        assertThat(ledger.postTransfer(transferId, from, to, new BigDecimal("40"), "INR")).isFalse();

        List<LedgerService.JournalDetail> journals = ledger.journalsForTransfer(transferId);
        assertThat(journals).hasSize(1);
        assertThat(journals.get(0).entries()).hasSize(2);
        assertThat(ledger.statement(from).lines()).hasSize(1);
    }

    /** BR-2 enforced by the database itself, not just by our code. */
    @Test
    void anUnbalancedJournalIsRefusedAtCommit() {
        UUID journalId = UUID.randomUUID();

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            repo.insertJournal(journalId, UUID.randomUUID(), "TRANSFER", "INR");
            repo.insertEntry(journalId, UUID.randomUUID(), new BigDecimal("-100"), "INR");
            repo.insertEntry(journalId, UUID.randomUUID(), new BigDecimal("40"), "INR");
        })).hasStackTraceContaining("not balanced");

        assertThat(repo.findEntries(journalId)).isEmpty();
    }

    @Test
    void aJournalWithoutEntriesIsRefusedAtCommit() {
        UUID journalId = UUID.randomUUID();

        assertThatThrownBy(() -> tx.executeWithoutResult(status ->
                repo.insertJournal(journalId, UUID.randomUUID(), "TRANSFER", "INR")))
                .hasStackTraceContaining("fewer than two entries");
    }

    /** BR-4: posted entries can never be edited or deleted. */
    @Test
    void postedHistoryIsAppendOnly() {
        UUID transferId = UUID.randomUUID();
        ledger.postTransfer(transferId, UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("10"), "INR");

        assertThatThrownBy(() -> jdbc.sql("""
                UPDATE ledger_entries SET amount = amount * 2
                WHERE journal_id IN (SELECT id FROM journals WHERE transfer_id = :t)
                """).param("t", transferId).update())
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql("""
                DELETE FROM ledger_entries
                WHERE journal_id IN (SELECT id FROM journals WHERE transfer_id = :t)
                """).param("t", transferId).update())
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM journals WHERE transfer_id = :t")
                .param("t", transferId).update())
                .isInstanceOf(DataAccessException.class);
    }

    /** NFR-1 */
    @Test
    void integrityReportProvesTheBooksBalance() {
        ledger.postTransfer(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("12.5"), "INR");
        ledger.postTransfer(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("999"), "INR");

        LedgerService.IntegrityReport report = ledger.integrity();

        assertThat(report.balanced()).isTrue();
        assertThat(report.netSum()).isEqualByComparingTo("0");
        assertThat(report.unbalancedJournalIds()).isEmpty();
        assertThat(report.incompleteJournalIds()).isEmpty();
        assertThat(report.journalCount()).isGreaterThanOrEqualTo(2);
        assertThat(report.entryCount()).isEqualTo(report.journalCount() * 2);
    }

    @Test
    void invalidTransfersAreNotPosted() {
        UUID account = UUID.randomUUID();
        assertThatThrownBy(() -> ledger.postTransfer(UUID.randomUUID(), account, account, BigDecimal.TEN, "INR"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ledger.postTransfer(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                BigDecimal.ZERO, "INR"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
