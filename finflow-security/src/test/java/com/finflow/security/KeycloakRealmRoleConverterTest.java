package com.finflow.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

class KeycloakRealmRoleConverterTest {

    private final KeycloakRealmRoleConverter converter = new KeycloakRealmRoleConverter();

    private Jwt.Builder jwt() {
        return Jwt.withTokenValue("token").header("alg", "none").subject("user-1");
    }

    @Test
    void mapsRealmRolesToRolePrefixedAuthorities() {
        Jwt jwt = jwt().claim("realm_access", Map.of("roles", List.of("customer", "ops"))).build();

        assertThat(converter.convert(jwt))
                .extracting(GrantedAuthority::getAuthority)
                .containsExactlyInAnyOrder("ROLE_customer", "ROLE_ops");
    }

    @Test
    void returnsEmptyWhenNoRealmAccessClaim() {
        assertThat(converter.convert(jwt().build())).isEmpty();
    }

    @Test
    void returnsEmptyWhenRolesMissing() {
        Jwt jwt = jwt().claim("realm_access", Map.of()).build();
        assertThat(converter.convert(jwt)).isEmpty();
    }
}
