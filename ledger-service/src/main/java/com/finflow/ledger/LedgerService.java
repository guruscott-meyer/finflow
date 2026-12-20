package com.finflow.ledger;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LedgerService {

    public record Statement(UUID accountId, BigDecimal netMovement, List<StatementLine> lines) {
    }

    public record JournalDetail(Journal journal, BigDecimal sum, List<LedgerEntry> entries) {
    }

    public record IntegrityReport(boolean balanced, long journalCount, long entryCount, BigDecimal netSum,
                                  List<UUID> unbalancedJournalIds, List<UUID> incompleteJournalIds) {
    }

    private final LedgerRepository repo;

    public LedgerService(LedgerRepository repo) {
        this.repo = repo;
    }

    /**
     * Records a completed transfer as one balanced journal: the sender's account is debited
     * (negative entry) and the receiver's credited (positive entry). Safe to call twice for
     * the same transfer; the second call does nothing and returns false.
     */
    @Transactional
    public boolean postTransfer(UUID transferId, UUID fromAccountId, UUID toAccountId,
                                BigDecimal amount, String currency) {
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalArgumentException("Amount must be positive");
        }
        if (fromAccountId.equals(toAccountId)) {
            throw new IllegalArgumentException("Sender and receiver must be different accounts");
        }
        UUID journalId = UUID.randomUUID();
        if (!repo.insertJournal(journalId, transferId, "TRANSFER", currency)) {
            return false;
        }
        repo.insertEntry(journalId, fromAccountId, amount.negate(), currency);
        repo.insertEntry(journalId, toAccountId, amount, currency);
        return true;
    }

    /**
     * Records the reversal of a transfer (fraud claw-back) as a new journal that mirrors the
     * original with every amount negated. The original journal is left untouched (BR-4).
     * Safe to call twice; the second call does nothing and returns false.
     */
    @Transactional
    public boolean postReversal(UUID transferId) {
        Journal original = repo.findJournal(transferId, "TRANSFER").orElseThrow(() ->
                new IllegalStateException("Cannot reverse transfer " + transferId + ": it is not in the ledger"));
        UUID journalId = UUID.randomUUID();
        if (!repo.insertReversalJournal(journalId, transferId, original.currency(), original.id())) {
            return false;
        }
        for (LedgerEntry entry : repo.findEntries(original.id())) {
            repo.insertEntry(journalId, entry.accountId(), entry.amount().negate(), entry.currency());
        }
        return true;
    }

    /** FR-L3 */
    @Transactional(readOnly = true)
    public Statement statement(UUID accountId) {
        List<StatementLine> lines = repo.statement(accountId);
        BigDecimal net = lines.stream().map(StatementLine::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Statement(accountId, net, lines);
    }

    /** How a transfer was recorded (empty if it never completed). */
    @Transactional(readOnly = true)
    public List<JournalDetail> journalsForTransfer(UUID transferId) {
        return repo.findJournalsByTransfer(transferId).stream().map(journal -> {
            List<LedgerEntry> entries = repo.findEntries(journal.id());
            BigDecimal sum = entries.stream().map(LedgerEntry::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
            return new JournalDetail(journal, sum, entries);
        }).toList();
    }

    /** NFR-1: proof that the books balance. A snapshot read, so the counts and sums agree. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public IntegrityReport integrity() {
        List<UUID> unbalanced = repo.unbalancedJournalIds();
        List<UUID> incomplete = repo.incompleteJournalIds();
        BigDecimal netSum = repo.netSum();
        boolean balanced = unbalanced.isEmpty() && incomplete.isEmpty() && netSum.signum() == 0;
        return new IntegrityReport(balanced, repo.countJournals(), repo.countEntries(), netSum,
                unbalanced, incomplete);
    }
}
