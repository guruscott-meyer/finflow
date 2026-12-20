package com.finflow.ledger;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class LedgerRepository {

    private static final RowMapper<Journal> JOURNAL_MAPPER = (rs, n) -> new Journal(
            rs.getObject("id", UUID.class),
            rs.getObject("transfer_id", UUID.class),
            rs.getString("kind"),
            rs.getString("currency"),
            rs.getObject("reverses_journal_id", UUID.class),
            rs.getObject("created_at", OffsetDateTime.class).toInstant());

    private static final RowMapper<LedgerEntry> ENTRY_MAPPER = (rs, n) -> new LedgerEntry(
            rs.getLong("id"),
            rs.getObject("journal_id", UUID.class),
            rs.getObject("account_id", UUID.class),
            rs.getBigDecimal("amount"),
            rs.getString("currency"),
            rs.getObject("created_at", OffsetDateTime.class).toInstant());

    private static final RowMapper<StatementLine> LINE_MAPPER = (rs, n) -> new StatementLine(
            rs.getLong("id"),
            rs.getObject("journal_id", UUID.class),
            rs.getObject("transfer_id", UUID.class),
            rs.getString("kind"),
            rs.getBigDecimal("amount"),
            rs.getString("currency"),
            rs.getObject("created_at", OffsetDateTime.class).toInstant());

    private static final RowMapper<UUID> UUID_MAPPER = (rs, n) -> rs.getObject(1, UUID.class);

    private final JdbcClient jdbc;

    public LedgerRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Returns false if this transfer was already posted (nothing is inserted). */
    public boolean insertJournal(UUID id, UUID transferId, String kind, String currency) {
        return jdbc.sql("""
                INSERT INTO journals (id, transfer_id, kind, currency)
                VALUES (:id, :transferId, :kind, :currency)
                ON CONFLICT (transfer_id, kind) DO NOTHING
                """)
                .param("id", id)
                .param("transferId", transferId)
                .param("kind", kind)
                .param("currency", currency)
                .update() == 1;
    }

    public void insertEntry(UUID journalId, UUID accountId, BigDecimal amount, String currency) {
        jdbc.sql("""
                INSERT INTO ledger_entries (journal_id, account_id, amount, currency)
                VALUES (:journalId, :accountId, :amount, :currency)
                """)
                .param("journalId", journalId)
                .param("accountId", accountId)
                .param("amount", amount)
                .param("currency", currency)
                .update();
    }

    /** Returns false if this transfer was already reversed (nothing is inserted). */
    public boolean insertReversalJournal(UUID id, UUID transferId, String currency, UUID reversesJournalId) {
        return jdbc.sql("""
                INSERT INTO journals (id, transfer_id, kind, currency, reverses_journal_id)
                VALUES (:id, :transferId, 'REVERSAL', :currency, :reverses)
                ON CONFLICT (transfer_id, kind) DO NOTHING
                """)
                .param("id", id)
                .param("transferId", transferId)
                .param("currency", currency)
                .param("reverses", reversesJournalId)
                .update() == 1;
    }

    public Optional<Journal> findJournal(UUID transferId, String kind) {
        return jdbc.sql("SELECT id, transfer_id, kind, currency, reverses_journal_id, created_at FROM journals "
                        + "WHERE transfer_id = :transferId AND kind = :kind")
                .param("transferId", transferId)
                .param("kind", kind)
                .query(JOURNAL_MAPPER)
                .optional();
    }

    public List<Journal> findJournalsByTransfer(UUID transferId) {
        return jdbc.sql("SELECT id, transfer_id, kind, currency, reverses_journal_id, created_at FROM journals "
                        + "WHERE transfer_id = :transferId ORDER BY created_at, id")
                .param("transferId", transferId)
                .query(JOURNAL_MAPPER)
                .list();
    }

    public List<LedgerEntry> findEntries(UUID journalId) {
        return jdbc.sql("SELECT id, journal_id, account_id, amount, currency, created_at "
                        + "FROM ledger_entries WHERE journal_id = :journalId ORDER BY id")
                .param("journalId", journalId)
                .query(ENTRY_MAPPER)
                .list();
    }

    public List<StatementLine> statement(UUID accountId) {
        return jdbc.sql("""
                SELECT e.id, e.journal_id, j.transfer_id, j.kind, e.amount, e.currency, e.created_at
                FROM ledger_entries e
                JOIN journals j ON j.id = e.journal_id
                WHERE e.account_id = :accountId
                ORDER BY e.id
                """)
                .param("accountId", accountId)
                .query(LINE_MAPPER)
                .list();
    }

    public long countJournals() {
        return jdbc.sql("SELECT count(*) FROM journals").query(Long.class).single();
    }

    public long countEntries() {
        return jdbc.sql("SELECT count(*) FROM ledger_entries").query(Long.class).single();
    }

    public BigDecimal netSum() {
        return jdbc.sql("SELECT COALESCE(SUM(amount), 0) FROM ledger_entries")
                .query(BigDecimal.class).single();
    }

    public List<UUID> unbalancedJournalIds() {
        return jdbc.sql("SELECT journal_id FROM ledger_entries GROUP BY journal_id HAVING SUM(amount) <> 0")
                .query(UUID_MAPPER).list();
    }

    public List<UUID> incompleteJournalIds() {
        return jdbc.sql("""
                SELECT j.id FROM journals j
                LEFT JOIN ledger_entries e ON e.journal_id = j.id
                GROUP BY j.id HAVING COUNT(e.id) < 2
                """)
                .query(UUID_MAPPER).list();
    }
}
