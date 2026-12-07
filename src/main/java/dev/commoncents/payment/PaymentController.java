package dev.commoncents.payment;

import dev.commoncents.auth.ApiKeyAuthFilter;
import dev.commoncents.auth.ApiKeyPrincipal;
import dev.commoncents.common.ApiException;
import dev.commoncents.idempotency.IdempotencyService;
import dev.commoncents.idempotency.IdempotencyService.ApiResult;
import dev.commoncents.ledger.LedgerService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.function.Function;

/**
 * HTTP layer for payment intents. All POSTs go through {@link IdempotencyService}, so a client
 * that retries with the same Idempotency-Key gets the original response instead of a second charge.
 */
@RestController
public class PaymentController {

    private final PaymentService payments;
    private final LedgerService ledger;
    private final IdempotencyService idempotency;

    public PaymentController(PaymentService payments, LedgerService ledger, IdempotencyService idempotency) {
        this.payments = payments;
        this.ledger = ledger;
        this.idempotency = idempotency;
    }

    @PostMapping("/v1/payment_intents")
    public ResponseEntity<String> create(
            @RequestAttribute(ApiKeyAuthFilter.PRINCIPAL_ATTR) ApiKeyPrincipal caller,
            @RequestHeader(value = IdempotencyService.HEADER, required = false) String idempotencyKey,
            @RequestBody PaymentService.CreatePaymentIntentRequest body,
            HttpServletRequest http) {
        return idempotency.execute(caller, idempotencyKey, "POST", http.getRequestURI(), body,
                () -> new ApiResult(201, payments.create(body)));
    }

    @GetMapping("/v1/payment_intents/{id}")
    public PaymentIntent get(@PathVariable("id") String id) {
        return payments.get(id);
    }

    @GetMapping("/v1/payment_intents")
    public List<PaymentIntent> list(@RequestParam(name = "customer_id", required = false) String customerId,
                                    @RequestParam(name = "limit", defaultValue = "20") int limit) {
        if (customerId == null || customerId.isBlank()) {
            throw ApiException.badRequest("parameter_missing", "customer_id query parameter is required");
        }
        return payments.listForCustomer(customerId, limit);
    }

    @GetMapping("/v1/payment_intents/{id}/ledger_entries")
    public List<LedgerService.Entry> ledgerEntries(@PathVariable("id") String id) {
        payments.get(id); // 404 if unknown
        return ledger.entriesForPaymentIntent(id);
    }

    @PostMapping("/v1/payment_intents/{id}/confirm")
    public ResponseEntity<String> confirm(@RequestAttribute(ApiKeyAuthFilter.PRINCIPAL_ATTR) ApiKeyPrincipal caller,
                                          @RequestHeader(value = IdempotencyService.HEADER, required = false) String key,
                                          @PathVariable("id") String id, HttpServletRequest http) {
        return action(caller, key, id, http, payments::confirm);
    }

    @PostMapping("/v1/payment_intents/{id}/capture")
    public ResponseEntity<String> capture(@RequestAttribute(ApiKeyAuthFilter.PRINCIPAL_ATTR) ApiKeyPrincipal caller,
                                          @RequestHeader(value = IdempotencyService.HEADER, required = false) String key,
                                          @PathVariable("id") String id, HttpServletRequest http) {
        return action(caller, key, id, http, payments::capture);
    }

    @PostMapping("/v1/payment_intents/{id}/refund")
    public ResponseEntity<String> refund(@RequestAttribute(ApiKeyAuthFilter.PRINCIPAL_ATTR) ApiKeyPrincipal caller,
                                         @RequestHeader(value = IdempotencyService.HEADER, required = false) String key,
                                         @PathVariable("id") String id, HttpServletRequest http) {
        return action(caller, key, id, http, payments::refund);
    }

    @PostMapping("/v1/payment_intents/{id}/cancel")
    public ResponseEntity<String> cancel(@RequestAttribute(ApiKeyAuthFilter.PRINCIPAL_ATTR) ApiKeyPrincipal caller,
                                         @RequestHeader(value = IdempotencyService.HEADER, required = false) String key,
                                         @PathVariable("id") String id, HttpServletRequest http) {
        return action(caller, key, id, http, payments::cancel);
    }

    private ResponseEntity<String> action(ApiKeyPrincipal caller, String key, String id, HttpServletRequest http,
                                          Function<String, PaymentIntent> operation) {
        return idempotency.execute(caller, key, "POST", http.getRequestURI(), null,
                () -> new ApiResult(200, operation.apply(id)));
    }
}
