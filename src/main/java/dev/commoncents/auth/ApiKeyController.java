package dev.commoncents.auth;

import dev.commoncents.common.ApiException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Lets a WRITE key mint new keys (e.g. a read-only key for a dashboard). */
@RestController
public class ApiKeyController {

    private final ApiKeyService apiKeys;

    public ApiKeyController(ApiKeyService apiKeys) {
        this.apiKeys = apiKeys;
    }

    public record CreateKeyRequest(String scope, String label) {}

    @PostMapping("/v1/api_keys")
    public ResponseEntity<ApiKeyService.CreatedKey> create(@RequestBody CreateKeyRequest request) {
        Scope scope;
        try {
            scope = Scope.valueOf(request.scope() == null ? "" : request.scope().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("invalid_scope", "scope must be READ or WRITE");
        }
        return ResponseEntity.status(201).body(apiKeys.create(scope, request.label()));
    }
}
