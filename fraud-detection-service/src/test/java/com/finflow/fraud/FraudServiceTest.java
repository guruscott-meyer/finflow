package com.finflow.fraud;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.finflow.events.FinflowMessage;
import com.finflow.events.TransferCompleted;
import com.finflow.events.TransferFlagged;

@SpringBootTest
@Import(PostgresTestConfig.class)
class FraudServiceTest {

    @Autowired
    FraudService fraud;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ObjectMapper mapper;

    /** Rules are shared database state, so every test starts from the defaults. */
    @BeforeEach
    void resetRules() {
        jdbc.sql("UPDATE fraud_rules SET enabled = TRUE, amount_threshold = 50000 WHERE code = 'AMOUNT_THRESHOLD'")
                .update();
        jdbc.sql("UPDATE fraud_rules SET enabled = TRUE, max_transfers = 5, window_seconds = 60 "
                + "WHERE code = 'VELOCITY'").update();
    }

    /**
     * Every test uses its own sender. The velocity rule counts a sender's recent transfers, and the
     * database is shared between tests, so reusing one sender would make tests affect each other.
     */
    private static String newSender() {
        return "sender-" + UUID.randomUUID();
    }

    private TransferCompleted completed(String sender, String amount, Instant at) {
        return new TransferCompleted(UUID.randomUUID(), at, UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), new BigDecimal(amount), "INR", sender);
    }

    private List<TransferFlagged> published(UUID transferId) throws Exception {
        List<String> payloads = jdbc.sql("SELECT payload FROM outbox WHERE payload LIKE :p ORDER BY id")
                .param("p", "%" + transferId + "%")
                .query(String.class).list();
        List<TransferFlagged> result = new ArrayList<>();
        for (String payload : payloads) {
            FinflowMessage m = mapper.readValue(payload, FinflowMessage.class);
            if (m instanceof TransferFlagged flagged) {
                result.add(flagged);
            }
        }
        return result;
    }

    @Test
    void transferBelowTheThresholdIsNotFlagged() throws Exception {
        TransferCompleted event = completed(newSender(), "49999.99", Instant.now());

        assertThat(fraud.evaluate(event)).isFalse();
        assertThat(published(event.transferId())).isEmpty();
    }

    /** AC-4: a transfer at the threshold is flagged ("at or above"). */
    @Test
    void transferAtTheThresholdIsFlagged() throws Exception {
        TransferCompleted event = completed(newSender(), "50000", Instant.now());

        assertThat(fraud.evaluate(event)).isTrue();

        assertThat(published(event.transferId())).singleElement().satisfies(flag -> {
            assertThat(flag.reason()).isEqualTo("AMOUNT_THRESHOLD");
            assertThat(flag.fromAccountId()).isEqualTo(event.fromAccountId());
            assertThat(flag.toAccountId()).isEqualTo(event.toAccountId());
        });
        assertThat(fraud.recentFlags()).anyMatch(f -> f.transferId().equals(event.transferId()));
    }

    /** FR-F4: a changed threshold applies immediately, with no restart. */
    @Test
    void changingTheThresholdChangesTheOutcomeImmediately() throws Exception {
        assertThat(fraud.evaluate(completed(newSender(), "300", Instant.now()))).isFalse();

        fraud.updateRule("AMOUNT_THRESHOLD", null, new BigDecimal("200"), null, null);

        assertThat(fraud.evaluate(completed(newSender(), "300", Instant.now()))).isTrue();
    }

    @Test
    void disabledRuleDoesNotFlag() throws Exception {
        fraud.updateRule("AMOUNT_THRESHOLD", false, null, null, null);

        assertThat(fraud.evaluate(completed(newSender(), "60000", Instant.now()))).isFalse();
    }

    @Test
    void tooManyTransfersInTheWindowAreFlagged() throws Exception {
        fraud.updateRule("VELOCITY", null, null, 3, 60);
        String sender = "sender-" + UUID.randomUUID();
        Instant now = Instant.now();
        TransferCompleted first = completed(sender, "100", now);
        TransferCompleted second = completed(sender, "100", now);
        TransferCompleted third = completed(sender, "100", now);

        assertThat(fraud.evaluate(first)).isFalse();
        assertThat(fraud.evaluate(second)).isFalse();
        assertThat(fraud.evaluate(third)).isTrue();

        assertThat(published(third.transferId())).singleElement()
                .satisfies(flag -> assertThat(flag.reason()).isEqualTo("VELOCITY"));
    }

    @Test
    void transfersOutsideTheWindowAreNotCounted() throws Exception {
        fraud.updateRule("VELOCITY", null, null, 3, 60);
        String sender = "sender-" + UUID.randomUUID();
        Instant tenMinutesAgo = Instant.now().minusSeconds(600);

        fraud.evaluate(completed(sender, "100", tenMinutesAgo));
        fraud.evaluate(completed(sender, "100", tenMinutesAgo));
        fraud.evaluate(completed(sender, "100", tenMinutesAgo));

        assertThat(fraud.evaluate(completed(sender, "100", Instant.now()))).isFalse();
    }

    @Test
    void differentSendersAreCountedSeparately() throws Exception {
        fraud.updateRule("VELOCITY", null, null, 2, 60);
        Instant now = Instant.now();

        assertThat(fraud.evaluate(completed("sender-" + UUID.randomUUID(), "100", now))).isFalse();
        assertThat(fraud.evaluate(completed("sender-" + UUID.randomUUID(), "100", now))).isFalse();
    }

    @Test
    void transferThatTripsBothRulesCarriesBothReasons() throws Exception {
        fraud.updateRule("VELOCITY", null, null, 1, 60);
        TransferCompleted event = completed("sender-" + UUID.randomUUID(), "70000", Instant.now());

        assertThat(fraud.evaluate(event)).isTrue();

        assertThat(published(event.transferId())).singleElement()
                .satisfies(flag -> assertThat(flag.reason()).isEqualTo("AMOUNT_THRESHOLD,VELOCITY"));
    }

    /** BR-5: the same event delivered twice produces one flag and one message. */
    @Test
    void redeliveredEventIsEvaluatedOnlyOnce() throws Exception {
        TransferCompleted event = completed(newSender(), "90000", Instant.now());

        assertThat(fraud.evaluate(event)).isTrue();
        assertThat(fraud.evaluate(event)).isFalse();

        assertThat(published(event.transferId())).hasSize(1);
    }
}
