package com.finflow.account;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/accounts")
@PreAuthorize("hasAnyRole('customer','ops')")
public class AccountController {

    public record OpenAccountRequest(
            @NotBlank @Size(max = 200) String ownerName,
            @NotNull @DecimalMin("0") @Digits(integer = 15, fraction = 4) BigDecimal openingBalance,
            @NotNull @Pattern(regexp = "[A-Z]{3}") String currency) {
    }

    public record AccountResponse(UUID id, String ownerId, String ownerName, String currency,
                                  BigDecimal balance, Instant createdAt) {
        static AccountResponse from(Account a) {
            return new AccountResponse(a.id(), a.ownerId(), a.ownerName(), a.currency(),
                    a.balance(), a.createdAt());
        }
    }

    public record BalanceResponse(UUID accountId, String currency, BigDecimal balance) {
    }

    public record MovementView(long id, UUID operationId, MovementType type, BigDecimal amount,
                               BigDecimal balanceAfter, String reference, Instant createdAt) {
        static MovementView from(AccountMovement m) {
            return new MovementView(m.id(), m.operationId(), m.type(), m.amount(),
                    m.balanceAfter(), m.reference(), m.createdAt());
        }
    }

    public record StatementResponse(UUID accountId, String currency, BigDecimal balance,
                                    BigDecimal reconstructedBalance, List<MovementView> movements) {
    }

    private final AccountService accounts;

    public AccountController(AccountService accounts) {
        this.accounts = accounts;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AccountResponse open(@Valid @RequestBody OpenAccountRequest request,
                                @AuthenticationPrincipal Jwt jwt) {
        return AccountResponse.from(accounts.open(
                jwt.getSubject(), request.ownerName(), request.openingBalance(), request.currency()));
    }

    @GetMapping
    public List<AccountResponse> list(@AuthenticationPrincipal Jwt jwt) {
        return accounts.listOwnedBy(jwt.getSubject()).stream().map(AccountResponse::from).toList();
    }

    @GetMapping("/{id}")
    public AccountResponse get(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt,
                               Authentication auth) {
        return AccountResponse.from(accounts.getVisible(id, jwt.getSubject(), isOps(auth)));
    }

    @GetMapping("/{id}/balance")
    public BalanceResponse balance(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt,
                                   Authentication auth) {
        Account a = accounts.getVisible(id, jwt.getSubject(), isOps(auth));
        return new BalanceResponse(a.id(), a.currency(), a.balance());
    }

    @GetMapping("/{id}/movements")
    public StatementResponse movements(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt,
                                       Authentication auth) {
        AccountService.Statement s = accounts.statement(id, jwt.getSubject(), isOps(auth));
        return new StatementResponse(s.account().id(), s.account().currency(), s.account().balance(),
                s.reconstructedBalance(), s.movements().stream().map(MovementView::from).toList());
    }

    private static boolean isOps(Authentication auth) {
        return auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_ops"));
    }
}
