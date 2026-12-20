package com.finflow.fraud;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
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

@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresTestConfig.class)
class FraudApiTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    void resetRules() {
        jdbc.sql("UPDATE fraud_rules SET enabled = TRUE, amount_threshold = 50000 WHERE code = 'AMOUNT_THRESHOLD'")
                .update();
        jdbc.sql("UPDATE fraud_rules SET enabled = TRUE, max_transfers = 5, window_seconds = 60 "
                + "WHERE code = 'VELOCITY'").update();
    }

    private static RequestPostProcessor as(String role) {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    /** AC-5 */
    @Test
    void requestWithoutTokenIsUnauthorized() throws Exception {
        mvc.perform(get("/fraud/rules")).andExpect(status().isUnauthorized());
    }

    @Test
    void customersCannotSeeOrChangeRules() throws Exception {
        mvc.perform(get("/fraud/rules").with(as("customer"))).andExpect(status().isForbidden());
        mvc.perform(put("/fraud/rules/AMOUNT_THRESHOLD").with(as("customer"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"amountThreshold\":1}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void opsCanListTheDefaultRules() throws Exception {
        mvc.perform(get("/fraud/rules").with(as("ops")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[?(@.code=='AMOUNT_THRESHOLD')].amountThreshold").value(50000.0));
    }

    @Test
    void opsCanChangeTheThresholdWithoutTouchingOtherSettings() throws Exception {
        mvc.perform(put("/fraud/rules/AMOUNT_THRESHOLD").with(as("ops"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"amountThreshold\":1000}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.amountThreshold").value(1000.0))
                .andExpect(jsonPath("$.enabled").value(true));
    }

    @Test
    void ruleCanBeSwitchedOff() throws Exception {
        mvc.perform(put("/fraud/rules/VELOCITY").with(as("ops"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.maxTransfers").value(5));
    }

    @Test
    void invalidValuesAreRejected() throws Exception {
        mvc.perform(put("/fraud/rules/AMOUNT_THRESHOLD").with(as("ops"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"amountThreshold\":-5}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/fraud/rules/VELOCITY").with(as("ops"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"maxTransfers\":0}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void unknownRuleIsNotFound() throws Exception {
        mvc.perform(put("/fraud/rules/NO_SUCH_RULE").with(as("ops"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void opsCanListFlags() throws Exception {
        mvc.perform(get("/fraud/flags").with(as("ops"))).andExpect(status().isOk());
    }
}
