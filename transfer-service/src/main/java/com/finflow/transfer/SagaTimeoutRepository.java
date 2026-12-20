package com.finflow.transfer;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class SagaTimeoutRepository {

    private static final RowMapper<StuckTransfer> MAPPER = (rs, n) -> {
        OffsetDateTime escalatedAt = rs.getObject("escalated_at", OffsetDateTime.class);
        return new StuckTransfer(
                rs.getObject("id", UUID.class),
                TransferStatus.valueOf(rs.getString("status")),
                rs.getObject("from_account_id", UUID.class),
                rs.getObject("to_account_id", UUID.class),
                rs.getBigDecimal("amount"),
                rs.getString("currency"),
                rs.getString("requested_by"),
                rs.getInt("attempts"),
                escalatedAt == null ? null : escalatedAt.toInstant());
    };

    private final JdbcClient jdbc;

    public SagaTimeoutRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Transfers that are waiting for an answer, have not changed status for timeoutSeconds, and whose
     * next retry is due. The wait between retries doubles each time (base, 2x base, 4x base, ...)
     * up to maxBackoffSeconds. Rows are locked, so two instances of the service never retry the same transfer.
     */
    public List<StuckTransfer> findDue(double timeoutSeconds, double baseBackoffSeconds, double maxBackoffSeconds) {
        return jdbc.sql("""
                SELECT id, status, from_account_id, to_account_id, amount, currency, requested_by,
                       attempts, escalated_at
                FROM transfers
                WHERE status IN ('PENDING', 'DEBITED', 'COMPENSATING', 'REVERSING')
                  AND updated_at < now() - (:timeout * INTERVAL '1 second')
                  AND (last_attempt_at IS NULL
                       OR last_attempt_at < now() - (LEAST(:maxBackoff, :baseBackoff * POWER(2, attempts))
                                                     * INTERVAL '1 second'))
                ORDER BY updated_at
                LIMIT 50
                FOR UPDATE SKIP LOCKED
                """)
                .param("timeout", timeoutSeconds)
                .param("baseBackoff", baseBackoffSeconds)
                .param("maxBackoff", maxBackoffSeconds)
                .query(MAPPER)
                .list();
    }

    public void recordAttempt(UUID id) {
        jdbc.sql("UPDATE transfers SET attempts = attempts + 1, last_attempt_at = now() WHERE id = :id")
                .param("id", id)
                .update();
    }

    public void markEscalated(UUID id) {
        jdbc.sql("UPDATE transfers SET escalated_at = now() WHERE id = :id")
                .param("id", id)
                .update();
    }
}
