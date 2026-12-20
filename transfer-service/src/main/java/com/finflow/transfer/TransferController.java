package com.finflow.transfer;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/transfers")
@PreAuthorize("hasAnyRole('customer','ops')")
public class TransferController {

    public record TransferRequest(
            @NotNull UUID fromAccountId,
            @NotNull UUID toAccountId,
            @NotNull @DecimalMin("0.0001") @Digits(integer = 15, fraction = 4) BigDecimal amount,
            @NotNull @Pattern(regexp = "[A-Z]{3}") String currency) {
    }

    public record TransferResponse(UUID id, UUID fromAccountId, UUID toAccountId, BigDecimal amount,
                                   String currency, TransferStatus status, String failureReason,
                                   Instant createdAt, Instant updatedAt) {
        static TransferResponse from(Transfer t) {
            return new TransferResponse(t.id(), t.fromAccountId(), t.toAccountId(), t.amount(), t.currency(),
                    t.status(), t.failureReason(), t.createdAt(), t.updatedAt());
        }
    }

    private final TransferService transfers;

    public TransferController(TransferService transfers) {
        this.transfers = transfers;
    }

    /**
     * Accepts the transfer (202) and processes it asynchronously; poll GET /transfers/{id}
     * for the outcome. Retrying with the same Idempotency-Key returns the existing transfer (200).
     */
    @PostMapping
    @PreAuthorize("hasRole('customer')")
    public ResponseEntity<TransferResponse> create(@RequestHeader("Idempotency-Key") String idempotencyKey,
                                                   @Valid @RequestBody TransferRequest request,
                                                   @AuthenticationPrincipal Jwt jwt) {
        TransferService.RequestResult result = transfers.request(jwt.getSubject(), idempotencyKey,
                request.fromAccountId(), request.toAccountId(), request.amount(), request.currency());
        HttpStatus status = result.created() ? HttpStatus.ACCEPTED : HttpStatus.OK;
        return ResponseEntity.status(status).body(TransferResponse.from(result.transfer()));
    }

    @GetMapping("/{id}")
    public TransferResponse get(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt, Authentication auth) {
        boolean ops = auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_ops"));
        return TransferResponse.from(transfers.getVisible(id, jwt.getSubject(), ops));
    }
}
