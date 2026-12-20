package com.finflow.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import com.finflow.events.AccountDebited;
import com.finflow.events.TransferCompleted;
import com.finflow.events.TransferFailed;
import com.finflow.events.TransferFlagged;
import com.finflow.events.TransferReversalFailed;
import com.finflow.events.TransferReversed;
import com.finflow.events.TransferStep;

@SpringBootTest
@Import(PostgresTestConfig.class)
class NotificationServiceTest {

    @Autowired
    NotificationService notifications;

    private static String newUser() {
        return "user-" + UUID.randomUUID();
    }

    private TransferCompleted completed(UUID transferId, String sender, String amount) {
        return new TransferCompleted(UUID.randomUUID(), Instant.now(), transferId, UUID.randomUUID(),
                UUID.randomUUID(), new BigDecimal(amount), "INR", sender);
    }

    /** FR-N1 */
    @Test
    void completedTransferNotifiesTheSender() {
        String sender = newUser();
        UUID transferId = UUID.randomUUID();

        assertThat(notifications.handle(completed(transferId, sender, "250.0000"))).isTrue();

        assertThat(notifications.forUser(sender, false)).singleElement().satisfies(n -> {
            assertThat(n.type()).isEqualTo("TRANSFER_COMPLETED");
            assertThat(n.audience()).isEqualTo("USER");
            assertThat(n.transferId()).isEqualTo(transferId);
            assertThat(n.message()).contains("250 INR");
            assertThat(n.readAt()).isNull();
        });
    }

    /** FR-N1 */
    @Test
    void failedTransferNotifiesTheSenderWithAReadableReason() {
        String sender = newUser();
        UUID transferId = UUID.randomUUID();

        notifications.handle(new TransferFailed(UUID.randomUUID(), Instant.now(), transferId, UUID.randomUUID(),
                UUID.randomUUID(), new BigDecimal("5000"), "INR", sender, "INSUFFICIENT_FUNDS"));

        assertThat(notifications.forUser(sender, false)).singleElement().satisfies(n -> {
            assertThat(n.type()).isEqualTo("TRANSFER_FAILED");
            assertThat(n.severity()).isEqualTo("WARNING");
            assertThat(n.message()).contains("insufficient funds").contains("5000 INR");
        });
    }

    @Test
    void reversedTransferNotifiesTheSender() {
        String sender = newUser();
        UUID transferId = UUID.randomUUID();

        notifications.handle(new TransferReversed(UUID.randomUUID(), Instant.now(), transferId, UUID.randomUUID(),
                UUID.randomUUID(), new BigDecimal("250"), "INR", sender, "AMOUNT_THRESHOLD"));

        assertThat(notifications.forUser(sender, false)).singleElement()
                .satisfies(n -> assertThat(n.type()).isEqualTo("TRANSFER_REVERSED"));
    }

    /** FR-N2: the alert goes to ops, not to the sender. */
    @Test
    void flaggedTransferAlertsOpsAndNotTheSender() {
        String sender = newUser();
        UUID transferId = UUID.randomUUID();

        notifications.handle(new TransferFlagged(UUID.randomUUID(), Instant.now(), transferId, UUID.randomUUID(),
                UUID.randomUUID(), new BigDecimal("90000"), "INR", sender, "AMOUNT_THRESHOLD"));

        assertThat(notifications.forTransfer(transferId)).singleElement().satisfies(n -> {
            assertThat(n.audience()).isEqualTo("OPS");
            assertThat(n.recipient()).isNull();
            assertThat(n.type()).isEqualTo("TRANSFER_FLAGGED");
            assertThat(n.severity()).isEqualTo("ALERT");
            assertThat(n.message()).contains("AMOUNT_THRESHOLD");
        });
        assertThat(notifications.forUser(sender, false)).isEmpty();
        assertThat(notifications.alerts()).anyMatch(n -> n.transferId().equals(transferId));
    }

    @Test
    void failedReversalAlertsOps() {
        UUID transferId = UUID.randomUUID();

        notifications.handle(new TransferReversalFailed(UUID.randomUUID(), Instant.now(), transferId,
                UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("250"), "INR", newUser(),
                "REVERSAL_INSUFFICIENT_FUNDS"));

        assertThat(notifications.forTransfer(transferId)).singleElement().satisfies(n -> {
            assertThat(n.audience()).isEqualTo("OPS");
            assertThat(n.type()).isEqualTo("TRANSFER_REVERSAL_FAILED");
        });
    }

    /** BR-5: the same event delivered twice produces one notification. */
    @Test
    void redeliveredEventNotifiesOnlyOnce() {
        String sender = newUser();
        TransferCompleted event = completed(UUID.randomUUID(), sender, "100");

        assertThat(notifications.handle(event)).isTrue();
        assertThat(notifications.handle(event)).isFalse();

        assertThat(notifications.forUser(sender, false)).hasSize(1);
    }

    @Test
    void eventsThatNeedNoNotificationAreIgnored() {
        boolean created = notifications.handle(new AccountDebited(UUID.randomUUID(), Instant.now(),
                UUID.randomUUID(), TransferStep.DEBIT_SENDER, UUID.randomUUID(), UUID.randomUUID(),
                BigDecimal.TEN, BigDecimal.ONE));

        assertThat(created).isFalse();
    }

    @Test
    void customerCanMarkTheirOwnNotificationRead() {
        String sender = newUser();
        notifications.handle(completed(UUID.randomUUID(), sender, "100"));
        Notification notification = notifications.forUser(sender, false).get(0);

        assertThat(notifications.markRead(notification.id(), sender)).isTrue();

        assertThat(notifications.forUser(sender, false).get(0).readAt()).isNotNull();
        assertThat(notifications.forUser(sender, true)).isEmpty();
        assertThat(notifications.markRead(notification.id(), sender)).isTrue(); // harmless to repeat
    }

    @Test
    void nobodyElseCanMarkItRead() {
        String sender = newUser();
        notifications.handle(completed(UUID.randomUUID(), sender, "100"));
        Notification notification = notifications.forUser(sender, false).get(0);

        assertThat(notifications.markRead(notification.id(), newUser())).isFalse();

        assertThat(notifications.forUser(sender, false).get(0).readAt()).isNull();
    }

    @Test
    void newestNotificationComesFirst() {
        String sender = newUser();
        notifications.handle(completed(UUID.randomUUID(), sender, "1"));
        notifications.handle(completed(UUID.randomUUID(), sender, "2"));

        List<Notification> list = notifications.forUser(sender, false);

        assertThat(list).hasSize(2);
        assertThat(list.get(0).message()).contains("2 INR");
    }
}
