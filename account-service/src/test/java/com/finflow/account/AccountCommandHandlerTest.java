package com.finflow.account;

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
import com.finflow.account.Account;
import com.finflow.account.AccountCommandHandler;
import com.finflow.account.AccountService;
import com.finflow.events.AccountCreditRejected;
import com.finflow.events.AccountCredited;
import com.finflow.events.AccountDebitRejected;
import com.finflow.events.AccountDebited;
import com.finflow.events.CreditAccount;
import com.finflow.events.DebitAccount;
import com.finflow.events.FinflowMessage;
import com.finflow.events.TransferStep;

@SpringBootTest
@Import(PostgresTestConfig.class)
class AccountCommandHandlerTest {

    @Autowired
    AccountCommandHandler handler;

    @Autowired
    AccountService accounts;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ObjectMapper mapper;

    private Account openAccount(String balance) {
        return accounts.open("owner-" + UUID.randomUUID(), "Test Owner", new BigDecimal(balance), "INR");
    }

    private DebitAccount debit(UUID transferId, Account a, String amount, String currency, String requestedBy) {
        return new DebitAccount(UUID.randomUUID(), Instant.now(), transferId, TransferStep.DEBIT_SENDER,
                TransferStep.DEBIT_SENDER.operationIdFor(transferId), a.id(), new BigDecimal(amount),
                currency, requestedBy);
    }

    private CreditAccount credit(UUID transferId, UUID accountId, String amount) {
        return new CreditAccount(UUID.randomUUID(), Instant.now(), transferId, TransferStep.CREDIT_RECEIVER,
                TransferStep.CREDIT_RECEIVER.operationIdFor(transferId), accountId, new BigDecimal(amount), "INR");
    }

    private List<FinflowMessage> replies(UUID transferId) throws Exception {
        List<String> payloads = jdbc.sql("SELECT payload FROM outbox WHERE payload LIKE :p ORDER BY id")
                .param("p", "%" + transferId + "%")
                .query(String.class).list();
        List<FinflowMessage> messages = new ArrayList<>();
        for (String payload : payloads) {
            messages.add(mapper.readValue(payload, FinflowMessage.class));
        }
        return messages;
    }

    private BigDecimal balanceOf(Account a) {
        return accounts.getVisible(a.id(), a.ownerId(), false).balance();
    }

    @Test
    void debitSucceedsAndRepliesAccountDebited() throws Exception {
        Account a = openAccount("1000");
        UUID transferId = UUID.randomUUID();

        handler.handle(debit(transferId, a, "300", "INR", a.ownerId()));

        assertThat(balanceOf(a)).isEqualByComparingTo("700");
        assertThat(replies(transferId)).singleElement().isInstanceOfSatisfying(AccountDebited.class, e -> {
            assertThat(e.step()).isEqualTo(TransferStep.DEBIT_SENDER);
            assertThat(e.balanceAfter()).isEqualByComparingTo("700");
        });
    }

    @Test
    void insufficientFundsIsRejectedWithoutMovingMoney() throws Exception {
        Account a = openAccount("100");
        UUID transferId = UUID.randomUUID();

        handler.handle(debit(transferId, a, "500", "INR", a.ownerId()));

        assertThat(balanceOf(a)).isEqualByComparingTo("100");
        assertThat(replies(transferId)).singleElement().isInstanceOfSatisfying(AccountDebitRejected.class,
                e -> assertThat(e.reason()).isEqualTo("INSUFFICIENT_FUNDS"));
    }

    @Test
    void debitByANonOwnerIsRejected() throws Exception {
        Account a = openAccount("1000");
        UUID transferId = UUID.randomUUID();

        handler.handle(debit(transferId, a, "10", "INR", "someone-else"));

        assertThat(balanceOf(a)).isEqualByComparingTo("1000");
        assertThat(replies(transferId)).singleElement().isInstanceOfSatisfying(AccountDebitRejected.class,
                e -> assertThat(e.reason()).isEqualTo("ACCOUNT_NOT_FOUND"));
    }

    @Test
    void currencyMismatchIsRejected() throws Exception {
        Account a = openAccount("1000");
        UUID transferId = UUID.randomUUID();

        handler.handle(debit(transferId, a, "10", "USD", a.ownerId()));

        assertThat(balanceOf(a)).isEqualByComparingTo("1000");
        assertThat(replies(transferId)).singleElement().isInstanceOfSatisfying(AccountDebitRejected.class,
                e -> assertThat(e.reason()).isEqualTo("CURRENCY_MISMATCH"));
    }

    @Test
    void creditSucceedsAndRepliesAccountCredited() throws Exception {
        Account a = openAccount("0");
        UUID transferId = UUID.randomUUID();

        handler.handle(credit(transferId, a.id(), "250"));

        assertThat(balanceOf(a)).isEqualByComparingTo("250");
        assertThat(replies(transferId)).singleElement().isInstanceOf(AccountCredited.class);
    }

    /** AC-2: crediting an unknown receiver is rejected so the saga can refund the sender. */
    @Test
    void creditToUnknownAccountIsRejected() throws Exception {
        UUID transferId = UUID.randomUUID();

        handler.handle(credit(transferId, UUID.randomUUID(), "250"));

        assertThat(replies(transferId)).singleElement().isInstanceOfSatisfying(AccountCreditRejected.class,
                e -> assertThat(e.reason()).isEqualTo("ACCOUNT_NOT_FOUND"));
    }

    /** BR-5: Kafka may deliver a command twice; the money must move only once. */
    @Test
    void redeliveredCommandMovesMoneyOnlyOnce() throws Exception {
        Account a = openAccount("1000");
        UUID transferId = UUID.randomUUID();
        DebitAccount command = debit(transferId, a, "300", "INR", a.ownerId());

        handler.handle(command);
        handler.handle(command);

        assertThat(balanceOf(a)).isEqualByComparingTo("700");
        assertThat(replies(transferId)).hasSize(2).allMatch(m -> m instanceof AccountDebited);
    }
}
