package com.finflow.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.finflow.account.Account;
import com.finflow.account.AccountExceptions;
import com.finflow.account.AccountService;
import com.finflow.account.MovementType;

@SpringBootTest
@Import(PostgresTestConfig.class)
class AccountOperationsTest {

    @Autowired
    AccountService service;

    @Autowired
    JdbcClient jdbc;

    private Account openAccount(String balance) {
        return service.open("owner-" + UUID.randomUUID(), "Test Owner", new BigDecimal(balance), "INR");
    }

    private BigDecimal balanceOf(Account a) {
        return service.getVisible(a.id(), a.ownerId(), false).balance();
    }

    @Test
    void debitAndCreditChangeTheBalance() {
        Account a = openAccount("1000");

        service.apply(a.id(), UUID.randomUUID(), MovementType.DEBIT, new BigDecimal("300"), "t");
        service.apply(a.id(), UUID.randomUUID(), MovementType.CREDIT, new BigDecimal("50"), "t");

        assertThat(balanceOf(a)).isEqualByComparingTo("750");
    }

    @Test
    void overdraftIsRejectedAndBalanceUnchanged() {
        Account a = openAccount("100");

        assertThatThrownBy(() -> service.apply(a.id(), UUID.randomUUID(), MovementType.DEBIT,
                new BigDecimal("100.01"), "t"))
                .isInstanceOf(AccountExceptions.InsufficientFunds.class);

        assertThat(balanceOf(a)).isEqualByComparingTo("100");
    }

    @Test
    void replayedOperationIsAppliedOnlyOnce() {
        Account a = openAccount("1000");
        UUID operationId = UUID.randomUUID();

        var first = service.apply(a.id(), operationId, MovementType.DEBIT, new BigDecimal("300"), "t");
        var second = service.apply(a.id(), operationId, MovementType.DEBIT, new BigDecimal("300"), "t");

        assertThat(first.replayed()).isFalse();
        assertThat(second.replayed()).isTrue();
        assertThat(balanceOf(a)).isEqualByComparingTo("700");
    }

    @Test
    void reusingAnOperationIdForADifferentRequestIsAConflict() {
        Account a = openAccount("1000");
        UUID operationId = UUID.randomUUID();
        service.apply(a.id(), operationId, MovementType.DEBIT, new BigDecimal("300"), "t");

        assertThatThrownBy(() -> service.apply(a.id(), operationId, MovementType.DEBIT,
                new BigDecimal("301"), "t"))
                .isInstanceOf(AccountExceptions.IdempotencyConflict.class);
        assertThat(balanceOf(a)).isEqualByComparingTo("700");
    }

    @Test
    void balanceCanBeReconstructedFromHistory() {
        Account a = openAccount("1000");
        service.apply(a.id(), UUID.randomUUID(), MovementType.DEBIT, new BigDecimal("125.50"), "t");
        service.apply(a.id(), UUID.randomUUID(), MovementType.CREDIT, new BigDecimal("40"), "t");

        var statement = service.statement(a.id(), a.ownerId(), false);

        assertThat(statement.reconstructedBalance()).isEqualByComparingTo(statement.account().balance());
        assertThat(statement.movements()).hasSize(3);
    }

    /** BR-3 under concurrency: 20 parallel debits of 100 against 1000 -> exactly 10 succeed. */
    @Test
    void concurrentDebitsNeverOverdraw() throws Exception {
        Account a = openAccount("1000");
        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                Callable<Boolean> task = () -> {
                    try {
                        service.apply(a.id(), UUID.randomUUID(), MovementType.DEBIT,
                                new BigDecimal("100"), "race");
                        return true;
                    } catch (AccountExceptions.InsufficientFunds e) {
                        return false;
                    }
                };
                results.add(pool.submit(task));
            }
            long succeeded = 0;
            for (Future<Boolean> f : results) {
                if (f.get()) {
                    succeeded++;
                }
            }
            assertThat(succeeded).isEqualTo(10);
            assertThat(balanceOf(a)).isEqualByComparingTo("0");
        } finally {
            pool.shutdownNow();
        }
    }

    /** BR-4: the database itself refuses to alter or delete posted movements. */
    @Test
    void movementsAreAppendOnly() {
        Account a = openAccount("10");

        assertThatThrownBy(() -> jdbc.sql("UPDATE account_movements SET amount = 1 WHERE account_id = :id")
                .param("id", a.id()).update())
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM account_movements WHERE account_id = :id")
                .param("id", a.id()).update())
                .isInstanceOf(DataAccessException.class);
    }
}
