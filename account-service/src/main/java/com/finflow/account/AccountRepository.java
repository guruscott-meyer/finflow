package com.finflow.account;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class AccountRepository {

    private static final String ACCOUNT_COLUMNS =
            "id, owner_id, owner_name, currency, balance, created_at";
    private static final String MOVEMENT_COLUMNS =
            "id, operation_id, account_id, type, amount, balance_after, reference, created_at";

    private static final RowMapper<Account> ACCOUNT_MAPPER = (rs, n) -> new Account(
            rs.getObject("id", UUID.class),
            rs.getString("owner_id"),
            rs.getString("owner_name"),
            rs.getString("currency"),
            rs.getBigDecimal("balance"),
            rs.getObject("created_at", OffsetDateTime.class).toInstant());

    private static final RowMapper<AccountMovement> MOVEMENT_MAPPER = (rs, n) -> new AccountMovement(
            rs.getLong("id"),
            rs.getObject("operation_id", UUID.class),
            rs.getObject("account_id", UUID.class),
            MovementType.valueOf(rs.getString("type")),
            rs.getBigDecimal("amount"),
            rs.getBigDecimal("balance_after"),
            rs.getString("reference"),
            rs.getObject("created_at", OffsetDateTime.class).toInstant());

    private final JdbcClient jdbc;

    public AccountRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insertAccount(UUID id, String ownerId, String ownerName, String currency, BigDecimal balance) {
        jdbc.sql("""
                INSERT INTO accounts (id, owner_id, owner_name, currency, balance)
                VALUES (:id, :ownerId, :ownerName, :currency, :balance)
                """)
                .param("id", id)
                .param("ownerId", ownerId)
                .param("ownerName", ownerName)
                .param("currency", currency)
                .param("balance", balance)
                .update();
    }

    public Optional<Account> findById(UUID id) {
        return jdbc.sql("SELECT " + ACCOUNT_COLUMNS + " FROM accounts WHERE id = :id")
                .param("id", id)
                .query(ACCOUNT_MAPPER)
                .optional();
    }

    /** Locks the row until the surrounding transaction ends, serialising changes per account. */
    public Optional<Account> findByIdForUpdate(UUID id) {
        return jdbc.sql("SELECT " + ACCOUNT_COLUMNS + " FROM accounts WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query(ACCOUNT_MAPPER)
                .optional();
    }

    public List<Account> findByOwner(String ownerId) {
        return jdbc.sql("SELECT " + ACCOUNT_COLUMNS
                        + " FROM accounts WHERE owner_id = :ownerId ORDER BY created_at, id")
                .param("ownerId", ownerId)
                .query(ACCOUNT_MAPPER)
                .list();
    }

    public void updateBalance(UUID id, BigDecimal balance) {
        jdbc.sql("UPDATE accounts SET balance = :balance WHERE id = :id")
                .param("balance", balance)
                .param("id", id)
                .update();
    }

    public void insertMovement(UUID operationId, UUID accountId, MovementType type,
                               BigDecimal amount, BigDecimal balanceAfter, String reference) {
        jdbc.sql("""
                INSERT INTO account_movements
                    (operation_id, account_id, type, amount, balance_after, reference)
                VALUES (:operationId, :accountId, :type, :amount, :balanceAfter, :reference)
                """)
                .param("operationId", operationId)
                .param("accountId", accountId)
                .param("type", type.name())
                .param("amount", amount)
                .param("balanceAfter", balanceAfter)
                .param("reference", reference)
                .update();
    }

    public Optional<AccountMovement> findMovementByOperationId(UUID operationId) {
        return jdbc.sql("SELECT " + MOVEMENT_COLUMNS
                        + " FROM account_movements WHERE operation_id = :operationId")
                .param("operationId", operationId)
                .query(MOVEMENT_MAPPER)
                .optional();
    }

    public List<AccountMovement> findMovements(UUID accountId) {
        return jdbc.sql("SELECT " + MOVEMENT_COLUMNS
                        + " FROM account_movements WHERE account_id = :accountId ORDER BY id")
                .param("accountId", accountId)
                .query(MOVEMENT_MAPPER)
                .list();
    }

    /** FR-A3: the balance rebuilt purely from the movement history. */
    public BigDecimal reconstructedBalance(UUID accountId) {
        return jdbc.sql("""
                SELECT COALESCE(SUM(CASE WHEN type = 'DEBIT' THEN -amount ELSE amount END), 0)
                FROM account_movements WHERE account_id = :accountId
                """)
                .param("accountId", accountId)
                .query(BigDecimal.class)
                .single();
    }
}
