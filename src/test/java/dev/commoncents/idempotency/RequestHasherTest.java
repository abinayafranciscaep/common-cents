package dev.commoncents.idempotency;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RequestHasherTest {

    private final RequestHasher hasher = new RequestHasher(new ObjectMapper());

    record Body(String customerId, long amount, String currency) {}

    @Test
    void sameContentGivesSameHash() {
        assertThat(hasher.hash("POST", "/v1/payment_intents", new Body("cus_1", 100, "usd")))
                .isEqualTo(hasher.hash("POST", "/v1/payment_intents", new Body("cus_1", 100, "usd")));
    }

    @Test
    void mapKeyOrderDoesNotMatter() {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("amount", 100);
        a.put("currency", "usd");
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("currency", "usd");
        b.put("amount", 100);
        assertThat(hasher.hash("POST", "/x", a)).isEqualTo(hasher.hash("POST", "/x", b));
    }

    @Test
    void anyValueOrPathChangeGivesADifferentHash() {
        String base = hasher.hash("POST", "/v1/payment_intents", new Body("cus_1", 100, "usd"));
        assertThat(hasher.hash("POST", "/v1/payment_intents", new Body("cus_1", 101, "usd"))).isNotEqualTo(base);
        assertThat(hasher.hash("POST", "/v1/customers", new Body("cus_1", 100, "usd"))).isNotEqualTo(base);
    }
}
