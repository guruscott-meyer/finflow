package com.finflow.account;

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
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.jayway.jsonpath.JsonPath;

@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresTestConfig.class)
class AccountApiTest {

    @Autowired
    MockMvc mvc;

    private static RequestPostProcessor user(String sub, String role) {
        return jwt().jwt(j -> j.subject(sub)).authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    private static String newSub() {
        return UUID.randomUUID().toString();
    }

    private String openAccount(String sub, String openingBalance) throws Exception {
        String body = mvc.perform(post("/accounts")
                .with(user(sub, "customer"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"ownerName\":\"Test Owner\",\"openingBalance\":" + openingBalance
                        + ",\"currency\":\"INR\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.id");
    }

    private String debitJson(UUID operationId, String amount) {
        return "{\"operationId\":\"" + operationId + "\",\"amount\":" + amount + ",\"reference\":\"test\"}";
    }

    @Test
    void ownerCanOpenAndReadAccount() throws Exception {
        String sub = newSub();
        String id = openAccount(sub, "1000");

        mvc.perform(get("/accounts/" + id + "/balance").with(user(sub, "customer")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value(1000.0))
                .andExpect(jsonPath("$.currency").value("INR"));

        mvc.perform(get("/accounts/" + id).with(user(sub, "customer")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ownerId").value(sub));
    }

    @Test
    void otherCustomerCannotSeeAccount() throws Exception {
        String id = openAccount(newSub(), "500");

        mvc.perform(get("/accounts/" + id).with(user(newSub(), "customer")))
                .andExpect(status().isNotFound());
    }

    @Test
    void opsCanSeeAnyAccount() throws Exception {
        String id = openAccount(newSub(), "500");

        mvc.perform(get("/accounts/" + id).with(user(newSub(), "ops")))
                .andExpect(status().isOk());
    }

    @Test
    void listReturnsOnlyCallersAccounts() throws Exception {
        String alice = newSub();
        openAccount(alice, "100");
        openAccount(alice, "200");
        openAccount(newSub(), "300");

        mvc.perform(get("/accounts").with(user(alice, "customer")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));
    }

    @Test
    void invalidOpenRequestsAreRejected() throws Exception {
        String sub = newSub();
        String[] badBodies = {
                "{\"ownerName\":\"A\",\"openingBalance\":100,\"currency\":\"inr\"}",
                "{\"ownerName\":\"A\",\"openingBalance\":-5,\"currency\":\"INR\"}",
                "{\"openingBalance\":100,\"currency\":\"INR\"}"
        };
        for (String body : badBodies) {
            mvc.perform(post("/accounts").with(user(sub, "customer"))
                    .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void movementsReconstructTheBalance() throws Exception {
        String sub = newSub();
        String id = openAccount(sub, "1000");
        mvc.perform(post("/internal/accounts/" + id + "/debit")
                .with(user("svc", "internal-service"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(debitJson(UUID.randomUUID(), "250")))
                .andExpect(status().isOk());

        mvc.perform(get("/accounts/" + id + "/movements").with(user(sub, "customer")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value(750.0))
                .andExpect(jsonPath("$.reconstructedBalance").value(750.0))
                .andExpect(jsonPath("$.movements.length()").value(2));
    }

    @Test
    void internalDebitIsIdempotent() throws Exception {
        String id = openAccount(newSub(), "1000");
        UUID operationId = UUID.randomUUID();
        String body = debitJson(operationId, "300");

        mvc.perform(post("/internal/accounts/" + id + "/debit")
                .with(user("svc", "internal-service"))
                .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balanceAfter").value(700.0))
                .andExpect(jsonPath("$.replayed").value(false));

        mvc.perform(post("/internal/accounts/" + id + "/debit")
                .with(user("svc", "internal-service"))
                .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balanceAfter").value(700.0))
                .andExpect(jsonPath("$.replayed").value(true));
    }

    /** AC-3: more than the balance is rejected and no money moves. */
    @Test
    void internalDebitRejectsOverdraft() throws Exception {
        String sub = newSub();
        String id = openAccount(sub, "100");

        mvc.perform(post("/internal/accounts/" + id + "/debit")
                .with(user("svc", "internal-service"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(debitJson(UUID.randomUUID(), "100.0001")))
                .andExpect(status().isUnprocessableEntity());

        mvc.perform(get("/accounts/" + id + "/balance").with(user(sub, "customer")))
                .andExpect(jsonPath("$.balance").value(100.0));
    }
}
