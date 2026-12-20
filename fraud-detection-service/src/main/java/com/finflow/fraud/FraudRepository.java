package com.finflow.fraud;

import java.math.BigDecimal;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class FraudRepository {

    private static final RowMapper<FraudRule> RULE_MAPPER = (rs, n) -> new FraudRule(
            rs.getString("code"),
            rs.getBoolean("enabled"),
            rs.getBigDecimal("amount_threshold"),
            rs.getObject("max_transfers", Integer.class),
            rs.getObject("window_seconds", Integer.class));

    private static final RowMapper<FraudFlag> FLAG_MAPPER = (rs, n) -> new FraudFlag(
            rs.getObject("transfer_id", UUID.class),
            rs.getString("reason"),
            rs.getObject("flagged_at", OffsetDateTime.class).toInstant(),
            rs.getObject("from_account_id", UUID.class),
            rs.getObject("to_account_id", UUID.class),
            rs.getBigDecimal("amount"),
            rs.getString("currency"),
            rs.getString("requested_by"));

    private final JdbcClient jdbc;

    public FraudRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    public List<FraudRule> findRules() {
        return jdbc.sql("SELECT code, enabled, amount_threshold, max_transfers, window_seconds "
                        + "FROM fraud_rules ORDER BY code")
                .query(RULE_MAPPER).list();
    }

    public Optional<FraudRule> findRule(String code) {
        return jdbc.sql("SELECT code, enabled, amount_threshold, max_transfers, window_seconds "
                        + "FROM fraud_rules WHERE code = :code")
                .param("code", code)
                .query(RULE_MAPPER).optional();
    }

    /** Only the values passed (not null) are changed. Returns the number of rows updated. */
    public int updateRule(String code, Boolean enabled, BigDecimal amountThreshold,
                          Integer maxTransfers, Integer windowSeconds) {
        return jdbc.sql("""
                UPDATE fraud_rules SET
                    enabled          = COALESCE(:enabled, enabled),
                    amount_threshold = COALESCE(:amountThreshold, amount_threshold),
                    max_transfers    = COALESCE(:maxTransfers, max_transfers),
                    window_seconds   = COALESCE(:windowSeconds, window_seconds),
                    updated_at       = now()
                WHERE code = :code
                """)
                .param("enabled", enabled, Types.BOOLEAN)
                .param("amountThreshold", amountThreshold, Types.NUMERIC)
                .param("maxTransfers", maxTransfers, Types.INTEGER)
                .param("windowSeconds", windowSeconds, Types.INTEGER)
                .param("code", code)
                .update();
    }

    /** Returns false if this transfer was already evaluated (nothing is inserted). */
    public boolean insertObserved(UUID transferId, String requestedBy, UUID from, UUID to,
                                  BigDecimal amount, String currency, Instant completedAt) {
        return jdbc.sql("""
                INSERT INTO observed_transfers
                    (transfer_id, requested_by, from_account_id, to_account_id, amount, currency, completed_at)
                VALUES (:transferId, :requestedBy, :from, :to, :amount, :currency, :completedAt)
                ON CONFLICT (transfer_id) DO NOTHING
                """)
                .param("transferId", transferId)
                .param("requestedBy", requestedBy)
                .param("from", from)
                .param("to", to)
                .param("amount", amount)
                .param("currency", currency)
                .param("completedAt", utc(completedAt))
                .update() == 1;
    }

    /** Transfers by this sender completed in the window ending at "at" (inclusive of "at"). */
    public long countRecent(String requestedBy, Instant at, int windowSeconds) {
        return jdbc.sql("""
                SELECT count(*) FROM observed_transfers
                WHERE requested_by = :requestedBy AND completed_at > :since AND completed_at <= :at
                """)
                .param("requestedBy", requestedBy)
                .param("since", utc(at.minusSeconds(windowSeconds)))
                .param("at", utc(at))
                .query(Long.class).single();
    }

    public void insertFlag(UUID transferId, String reason) {
        jdbc.sql("INSERT INTO fraud_flags (transfer_id, reason) VALUES (:transferId, :reason)")
                .param("transferId", transferId)
                .param("reason", reason)
                .update();
    }

    public List<FraudFlag> recentFlags(int limit) {
        return jdbc.sql("""
                SELECT f.transfer_id, f.reason, f.flagged_at, o.from_account_id, o.to_account_id,
                       o.amount, o.currency, o.requested_by
                FROM fraud_flags f
                JOIN observed_transfers o ON o.transfer_id = f.transfer_id
                ORDER BY f.flagged_at DESC
                LIMIT :limit
                """)
                .param("limit", limit)
                .query(FLAG_MAPPER).list();
    }
}
