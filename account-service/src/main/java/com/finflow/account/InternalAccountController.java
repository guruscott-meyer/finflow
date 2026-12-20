package com.finflow.account;

import java.math.BigDecimal;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Service-to-service operations (used by the transfer saga). Callable only with the
 * internal-service role, e.g. a client-credentials token from the finflow-service client.
 */
@RestController
@RequestMapping("/internal/accounts")
@PreAuthorize("hasRole('internal-service')")
public class InternalAccountController {

    public record MovementRequest(
            @NotNull UUID operationId,
            @NotNull @DecimalMin("0.0001") @Digits(integer = 15, fraction = 4) BigDecimal amount,
            @Size(max = 100) String reference) {
    }

    public record MovementOutcome(UUID operationId, UUID accountId, MovementType type,
                                  BigDecimal amount, BigDecimal balanceAfter, boolean replayed) {
        static MovementOutcome from(AccountService.MovementResult r) {
            AccountMovement m = r.movement();
            return new MovementOutcome(m.operationId(), m.accountId(), m.type(), m.amount(),
                    m.balanceAfter(), r.replayed());
        }
    }

    private final AccountService accounts;

    public InternalAccountController(AccountService accounts) {
        this.accounts = accounts;
    }

    @PostMapping("/{id}/debit")
    public MovementOutcome debit(@PathVariable UUID id, @Valid @RequestBody MovementRequest request) {
        return MovementOutcome.from(accounts.apply(
                id, request.operationId(), MovementType.DEBIT, request.amount(), request.reference()));
    }

    @PostMapping("/{id}/credit")
    public MovementOutcome credit(@PathVariable UUID id, @Valid @RequestBody MovementRequest request) {
        return MovementOutcome.from(accounts.apply(
                id, request.operationId(), MovementType.CREDIT, request.amount(), request.reference()));
    }
}
