package com.finflow.fraud;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Risk configuration and review. Restricted to ops. */
@RestController
@RequestMapping("/fraud")
@PreAuthorize("hasRole('ops')")
public class FraudController {

    /** Send only the fields you want to change. */
    public record UpdateRuleRequest(Boolean enabled, BigDecimal amountThreshold,
                                    Integer maxTransfers, Integer windowSeconds) {
    }

    private final FraudService fraud;

    public FraudController(FraudService fraud) {
        this.fraud = fraud;
    }

    @GetMapping("/rules")
    public List<FraudRule> rules() {
        return fraud.rules();
    }

    @PutMapping("/rules/{code}")
    public FraudRule updateRule(@PathVariable String code, @RequestBody UpdateRuleRequest request) {
        return fraud.updateRule(code.toUpperCase(Locale.ROOT), request.enabled(), request.amountThreshold(),
                        request.maxTransfers(), request.windowSeconds())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown rule " + code));
    }

    @GetMapping("/flags")
    public List<FraudFlag> flags() {
        return fraud.recentFlags();
    }
}
