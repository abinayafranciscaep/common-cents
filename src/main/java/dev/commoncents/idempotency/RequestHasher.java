package dev.commoncents.idempotency;

import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import dev.commoncents.common.Hashing;

/**
 * Fingerprints a request so a reused Idempotency-Key can be checked against the original.
 * The body is re-serialised with sorted keys, so whitespace and key order do not matter,
 * but any change to a value does.
 */
public final class RequestHasher {

    private final ObjectMapper canonical;

    @SuppressWarnings("deprecation") // configure(MapperFeature, ...) still works in Jackson 2.x; it is the simplest way on a copy
    public RequestHasher(ObjectMapper base) {
        this.canonical = base.copy()
                .configure(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY, true)
                .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
                .configure(SerializationFeature.INDENT_OUTPUT, false);
    }

    public String hash(String method, String path, Object body) {
        try {
            String canonicalBody = body == null ? "" : canonical.writeValueAsString(body);
            return Hashing.sha256Hex(method + "\n" + path + "\n" + canonicalBody);
        } catch (Exception e) {
            throw new IllegalArgumentException("Could not serialise request body", e);
        }
    }
}
