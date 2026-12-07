package dev.commoncents.ledger;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
public class LedgerController {

    private final LedgerService ledger;
    private final ReconciliationService reconciliation;

    public LedgerController(LedgerService ledger, ReconciliationService reconciliation) {
        this.ledger = ledger;
        this.reconciliation = reconciliation;
    }

    @GetMapping("/v1/ledger/balances")
    public List<LedgerService.Balance> balances() {
        return ledger.balances();
    }

    /** Runs reconciliation now and returns the report. "ok": true means the books balance. */
    @GetMapping("/v1/ledger/reconciliation")
    public ReconciliationService.Report reconcile() {
        return reconciliation.run();
    }
}
