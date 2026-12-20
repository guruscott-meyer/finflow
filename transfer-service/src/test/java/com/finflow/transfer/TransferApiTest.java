package com.finflow.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.jayway.jsonpath.JsonPath;

@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresTestConfig.class)
class TransferApiTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    private static RequestPostProcessor user(String sub, String role) {
        return jwt().jwt(j -> j.subject(sub)).authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    private static String newSub() {
        return UUID.randomUUID().toString();
    }

    private static String body(UUID from, UUID to, String amount) {
        return "{\"fromAccountId\":\"" + from + "\",\"toAccountId\":\"" + to + "\",\"amount\":" + amount
                + ",\"currency\":\"INR\"}";
    }

    private int debitCommandsFor(String transferId) {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE payload LIKE :id AND payload LIKE '%\"type\":\"DebitAccount\"%'")
                .param("id", "%" + transferId + "%")
                .query(Integer.class).single();
    }

    @Test
    void customerCanRequestATransfer() throws Exception {
        String sub = newSub();
        String response = mvc.perform(post("/transfers")
                .with(user(sub, "customer"))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(UUID.randomUUID(), UUID.randomUUID(), "250")))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(response, "$.id");

        mvc.perform(get("/transfers/" + id).with(user(sub, "customer")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"));
        assertThat(debitCommandsFor(id)).isEqualTo(1);
    }

    @Test
    void retryWithSameKeyReturnsTheSameTransferAndDoesNotRestartTheSaga() throws Exception {
        String sub = newSub();
        String key = UUID.randomUUID().toString();
        String json = body(UUID.randomUUID(), UUID.randomUUID(), "100");

        String first = mvc.perform(post("/transfers").with(user(sub, "customer"))
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(first, "$.id");

        mvc.perform(post("/transfers").with(user(sub, "customer"))
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id));

        assertThat(debitCommandsFor(id)).isEqualTo(1);
    }

    @Test
    void sameKeyWithDifferentRequestIsAConflict() throws Exception {
        String sub = newSub();
        String key = UUID.randomUUID().toString();
        UUID from = UUID.randomUUID();
        UUID to = UUID.randomUUID();

        mvc.perform(post("/transfers").with(user(sub, "customer")).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body(from, to, "100")))
                .andExpect(status().isAccepted());

        mvc.perform(post("/transfers").with(user(sub, "customer")).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body(from, to, "999")))
                .andExpect(status().isConflict());
    }

    /** FR-T6 */
    @Test
    void sameAccountOnBothSidesIsRejected() throws Exception {
        UUID account = UUID.randomUUID();
        mvc.perform(post("/transfers").with(user(newSub(), "customer"))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content(body(account, account, "10")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void invalidRequestsAreRejected() throws Exception {
        String sub = newSub();
        UUID from = UUID.randomUUID();
        UUID to = UUID.randomUUID();

        // negative amount
        mvc.perform(post("/transfers").with(user(sub, "customer"))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content(body(from, to, "-5")))
                .andExpect(status().isBadRequest());
        // missing Idempotency-Key header
        mvc.perform(post("/transfers").with(user(sub, "customer"))
                .contentType(MediaType.APPLICATION_JSON).content(body(from, to, "10")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void onlyTheRequesterOrOpsCanReadATransfer() throws Exception {
        String owner = newSub();
        String response = mvc.perform(post("/transfers").with(user(owner, "customer"))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(UUID.randomUUID(), UUID.randomUUID(), "10")))
                .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(response, "$.id");

        mvc.perform(get("/transfers/" + id).with(user(newSub(), "customer")))
                .andExpect(status().isNotFound());
        mvc.perform(get("/transfers/" + id).with(user(newSub(), "ops")))
                .andExpect(status().isOk());
    }

    /** AC-5 */
    @Test
    void requestWithoutTokenIsUnauthorized() throws Exception {
        mvc.perform(get("/transfers/" + UUID.randomUUID())).andExpect(status().isUnauthorized());
    }

    @Test
    void opsCannotInitiateTransfers() throws Exception {
        mvc.perform(post("/transfers").with(user(newSub(), "ops"))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(UUID.randomUUID(), UUID.randomUUID(), "10")))
                .andExpect(status().isForbidden());
    }
}
