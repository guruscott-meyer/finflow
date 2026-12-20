package com.finflow.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import com.finflow.events.TransferStuck;

@SpringBootTest
@Import(PostgresTestConfig.class)
class NotificationStuckTest {

    @Autowired
    NotificationService notifications;

    private TransferStuck stuck(UUID transferId, String sender) {
        return new TransferStuck(UUID.randomUUID(), Instant.now(), transferId, UUID.randomUUID(),
                UUID.randomUUID(), new BigDecimal("250"), "INR", sender, "PENDING", 5);
    }

    @Test
    void stuckTransferAlertsOpsOnce() {
        String sender = "user-" + UUID.randomUUID();
        UUID transferId = UUID.randomUUID();
        TransferStuck event = stuck(transferId, sender);

        assertThat(notifications.handle(event)).isTrue();
        assertThat(notifications.handle(event)).isFalse(); // redelivered

        assertThat(notifications.forTransfer(transferId)).singleElement().satisfies(n -> {
            assertThat(n.audience()).isEqualTo("OPS");
            assertThat(n.recipient()).isNull();
            assertThat(n.type()).isEqualTo("TRANSFER_STUCK");
            assertThat(n.severity()).isEqualTo("ALERT");
            assertThat(n.message()).contains("PENDING").contains("5 retries");
        });
        assertThat(notifications.forUser(sender, false)).isEmpty();
    }
}
