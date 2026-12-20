package com.finflow.notification;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.finflow.events.TransferCompleted;
import com.finflow.events.TransferFlagged;

@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresTestConfig.class)
class NotificationApiTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    NotificationService notifications;

    private static RequestPostProcessor user(String sub, String role) {
        return jwt().jwt(j -> j.subject(sub)).authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    private static String newUser() {
        return "user-" + UUID.randomUUID();
    }

    private UUID completedFor(String sender) {
        UUID transferId = UUID.randomUUID();
        notifications.handle(new TransferCompleted(UUID.randomUUID(), Instant.now(), transferId,
                UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("250"), "INR", sender));
        return transferId;
    }

    /** AC-5 */
    @Test
    void requestWithoutTokenIsUnauthorized() throws Exception {
        mvc.perform(get("/notifications")).andExpect(status().isUnauthorized());
    }

    @Test
    void customerSeesOnlyTheirOwnNotifications() throws Exception {
        String alice = newUser();
        UUID transferId = completedFor(alice);
        completedFor(newUser());

        mvc.perform(get("/notifications").with(user(alice, "customer")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].type").value("TRANSFER_COMPLETED"))
                .andExpect(jsonPath("$[0].transferId").value(transferId.toString()));
    }

    @Test
    void customerCanMarkReadAndFilterUnread() throws Exception {
        String alice = newUser();
        completedFor(alice);
        Notification notification = notifications.forUser(alice, false).get(0);

        mvc.perform(post("/notifications/" + notification.id() + "/read").with(user(alice, "customer")))
                .andExpect(status().isNoContent());

        mvc.perform(get("/notifications?unread=true").with(user(alice, "customer")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/notifications").with(user(alice, "customer")))
                .andExpect(jsonPath("$[0].readAt").isNotEmpty());
    }

    @Test
    void anotherCustomerCannotMarkItRead() throws Exception {
        String alice = newUser();
        completedFor(alice);
        Notification notification = notifications.forUser(alice, false).get(0);

        mvc.perform(post("/notifications/" + notification.id() + "/read").with(user(newUser(), "customer")))
                .andExpect(status().isNotFound());
    }

    @Test
    void customersCannotSeeOpsAlerts() throws Exception {
        mvc.perform(get("/notifications/alerts").with(user(newUser(), "customer")))
                .andExpect(status().isForbidden());
    }

    @Test
    void opsSeeAlertsButNotCustomerMessages() throws Exception {
        UUID transferId = UUID.randomUUID();
        notifications.handle(new TransferFlagged(UUID.randomUUID(), Instant.now(), transferId, UUID.randomUUID(),
                UUID.randomUUID(), new BigDecimal("90000"), "INR", newUser(), "AMOUNT_THRESHOLD"));

        mvc.perform(get("/notifications/alerts").with(user(newUser(), "ops")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.transferId=='" + transferId + "')].type").value("TRANSFER_FLAGGED"));
        mvc.perform(get("/notifications").with(user(newUser(), "ops")))
                .andExpect(status().isForbidden());
    }
}
