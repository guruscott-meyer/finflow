package com.finflow.ledger;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresTestConfig.class)
class LedgerApiTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    LedgerService ledger;

    private static RequestPostProcessor as(String role) {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    /** AC-5 */
    @Test
    void requestWithoutTokenIsUnauthorized() throws Exception {
        mvc.perform(get("/ledger/integrity")).andExpect(status().isUnauthorized());
    }

    @Test
    void customersCannotReadTheLedger() throws Exception {
        mvc.perform(get("/ledger/integrity").with(as("customer"))).andExpect(status().isForbidden());
        mvc.perform(get("/ledger/accounts/" + UUID.randomUUID() + "/statement").with(as("customer")))
                .andExpect(status().isForbidden());
    }

    @Test
    void opsCanReadAnAccountStatement() throws Exception {
        UUID from = UUID.randomUUID();
        ledger.postTransfer(UUID.randomUUID(), from, UUID.randomUUID(), new BigDecimal("100"), "INR");
        ledger.postTransfer(UUID.randomUUID(), from, UUID.randomUUID(), new BigDecimal("25"), "INR");

        mvc.perform(get("/ledger/accounts/" + from + "/statement").with(as("ops")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.netMovement").value(-125.0))
                .andExpect(jsonPath("$.lines.length()").value(2));
    }

    @Test
    void opsCanSeeHowATransferWasRecorded() throws Exception {
        UUID transferId = UUID.randomUUID();
        ledger.postTransfer(transferId, UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("60"), "INR");

        mvc.perform(get("/ledger/transfers/" + transferId).with(as("ops")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].sum").value(0.0))
                .andExpect(jsonPath("$[0].entries.length()").value(2));
    }

    @Test
    void unknownTransferIsNotFound() throws Exception {
        mvc.perform(get("/ledger/transfers/" + UUID.randomUUID()).with(as("ops")))
                .andExpect(status().isNotFound());
    }

    @Test
    void integrityEndpointReportsBalancedBooks() throws Exception {
        ledger.postTransfer(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("5"), "INR");

        mvc.perform(get("/ledger/integrity").with(as("ops")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balanced").value(true))
                .andExpect(jsonPath("$.netSum").value(0.0));
    }
}
