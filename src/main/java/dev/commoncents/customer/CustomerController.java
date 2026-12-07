package dev.commoncents.customer;

import dev.commoncents.auth.ApiKeyAuthFilter;
import dev.commoncents.auth.ApiKeyPrincipal;
import dev.commoncents.idempotency.IdempotencyService;
import dev.commoncents.idempotency.IdempotencyService.ApiResult;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CustomerController {

    private final CustomerService customers;
    private final IdempotencyService idempotency;

    public CustomerController(CustomerService customers, IdempotencyService idempotency) {
        this.customers = customers;
        this.idempotency = idempotency;
    }

    @PostMapping("/v1/customers")
    public ResponseEntity<String> create(
            @RequestAttribute(ApiKeyAuthFilter.PRINCIPAL_ATTR) ApiKeyPrincipal caller,
            @RequestHeader(value = IdempotencyService.HEADER, required = false) String idempotencyKey,
            @RequestBody CustomerService.CreateCustomerRequest body,
            HttpServletRequest http) {
        return idempotency.execute(caller, idempotencyKey, "POST", http.getRequestURI(), body,
                () -> new ApiResult(201, customers.create(body)));
    }

    @GetMapping("/v1/customers/{id}")
    public Customer get(@PathVariable("id") String id) {
        return customers.get(id);
    }
}
