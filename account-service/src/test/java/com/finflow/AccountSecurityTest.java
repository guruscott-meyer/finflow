package com.finflow.account;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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

@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresTestConfig.class)
class AccountSecurityTest {

    @Autowired
    MockMvc mvc;

    /** AC-5: a request without valid authentication is rejected. */
    @Test
    void requestWithoutTokenIsUnauthorized() throws Exception {
        mvc.perform(get("/accounts")).andExpect(status().isUnauthorized());
    }

    @Test
    void healthEndpointIsPublic() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }

    @Test
    void tokenWithoutKnownRoleCannotUseAccountApi() throws Exception {
        mvc.perform(get("/accounts").with(jwt())).andExpect(status().isForbidden());
    }

    @Test
    void customerCannotUseInternalEndpoints() throws Exception {
        mvc.perform(post("/internal/accounts/" + UUID.randomUUID() + "/debit")
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_customer")))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"operationId\":\"" + UUID.randomUUID() + "\",\"amount\":10}"))
                .andExpect(status().isForbidden());
    }
}
