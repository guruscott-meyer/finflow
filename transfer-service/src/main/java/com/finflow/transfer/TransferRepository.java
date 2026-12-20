package com.finflow.transfer;

import java.math.BigDecimal;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class TransferRepository {

    private static final String COLUMNS = "id, idempotency_key, requested_by, from_account_id, to_account_id, "
            + "amount, currency, status, failure_reason, created_at, updated_at";

    private static final RowMapper<Transfer> MAPPER = (rs, n) -> new Transfer(
            rs.getObject("id", UUID.class),
            rs.getString("idempotency_key"),
            rs.getString("requested_by"),
            rs.getObject("from_account_id", UUID.class),
            rs.getObject("to_account_id", UUID.class),
            rs.getBigDecimal("amount"),
            rs.getString("currency"),
            TransferStatus.valueOf(rs.getString("status")),
            rs.getString("failure_reason"),
            rs.getObject("created_at", OffsetDateTime.class).toInstant(),
            rs.getObject("updated_at", OffsetDateTime.class).toInstant());

    private final JdbcClient jdbc;

    public TransferRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(UUID id, String idempotencyKey, String requestedBy, UUID from, UUID to,
                       BigDecimal amount, String currency) {
        jdbc.sql("""
                INSERT INTO transfers
                    (id, idempotency_key, requested_by, from_account_id, to_account_id, amount, currency, status)
                VALUES (:id, :key, :requestedBy, :from, :to, :amount, :currency, 'PENDING')
                """)
                .param("id", id)
                .param("key", idempotencyKey)
                .param("requestedBy", requestedBy)
                .param("from", from)
                .param("to", to)
                .param("amount", amount)
                .param("currency", currency)
                .update();
    }

    public Optional<Transfer> findById(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM transfers WHERE id = :id")
                .param("id", id)
                .query(MAPPER)
                .optional();
    }

    public Optional<Transfer> findByIdForUpdate(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM transfers WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query(MAPPER)
                .optional();
    }

    public Optional<Transfer> findByRequesterAndKey(String requestedBy, String idempotencyKey) {
        return jdbc.sql("SELECT " + COLUMNS
                        + " FROM transfers WHERE requested_by = :requestedBy AND idempotency_key = :key")
                .param("requestedBy", requestedBy)
                .param("key", idempotencyKey)
                .query(MAPPER)
                .optional();
    }

    public void updateStatus(UUID id, TransferStatus status, String failureReason) {
        jdbc.sql("""
                UPDATE transfers
                SET status = :status, failure_reason = :reason, updated_at = now()
                WHERE id = :id
                """)
                .param("status", status.name())
                .param("reason", failureReason, Types.VARCHAR)
                .param("id", id)
                .update();
    }
}
