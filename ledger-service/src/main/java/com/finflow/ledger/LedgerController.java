package com.finflow.ledger;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Read-only audit API. Restricted to ops: the ledger does not know who owns an account
 * (that lives in the account service), so it cannot safely show customers their own entries.
 */
@RestController
@RequestMapping("/ledger")
@PreAuthorize("hasRole('ops')")
public class LedgerController {

    private final LedgerService ledger;

    public LedgerController(LedgerService ledger) {
        this.ledger = ledger;
    }

    @GetMapping("/accounts/{accountId}/statement")
    public LedgerService.Statement statement(@PathVariable UUID accountId) {
        return ledger.statement(accountId);
    }

    @GetMapping("/transfers/{transferId}")
    public List<LedgerService.JournalDetail> transfer(@PathVariable UUID transferId) {
        List<LedgerService.JournalDetail> journals = ledger.journalsForTransfer(transferId);
        if (journals.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "Transfer " + transferId + " has no ledger entries");
        }
        return journals;
    }

    @GetMapping("/integrity")
    public LedgerService.IntegrityReport integrity() {
        return ledger.integrity();
    }
}
