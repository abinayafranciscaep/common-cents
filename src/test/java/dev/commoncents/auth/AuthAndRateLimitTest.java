package dev.commoncents.auth;

import dev.commoncents.support.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs with a tiny rate limit (3 requests, almost no refill) so the 429 path is easy to hit. */
@TestPropertySource(properties = {
        "commoncents.rate-limit.capacity=3",
        "commoncents.rate-limit.refill-per-second=0.001"
})
class AuthAndRateLimitTest extends IntegrationTestBase {

    @Autowired
    ApiKeyService apiKeys;

    @Test
    void requestsWithoutAValidKeyAreRejected() {
        assertThat(get("/v1/ledger/balances", null).status()).isEqualTo(401);
        assertThat(get("/v1/ledger/balances", "cc_test_not_a_real_key").status()).isEqualTo(401);
    }

    @Test
    void readOnlyKeysCannotWrite() {
        String readKey = apiKeys.create(Scope.READ, "test").key();
        assertThat(get("/v1/ledger/balances", readKey).status()).isEqualTo(200);
        Resp write = post("/v1/customers", "{\"display_name\":\"x\"}", readKey, null);
        assertThat(write.status()).isEqualTo(403);
        assertThat(write.json().at("/error/code").asText()).isEqualTo("insufficient_scope");
    }

    @Test
    void tokenBucketReturns429WhenEmpty() {
        String key = apiKeys.create(Scope.READ, "rate-limit-test").key();
        for (int i = 0; i < 3; i++) {
            assertThat(get("/v1/ledger/balances", key).status()).isEqualTo(200);
        }
        Resp limited = get("/v1/ledger/balances", key);
        assertThat(limited.status()).isEqualTo(429);
        assertThat(limited.header("Retry-After")).isNotNull();
    }

    @Test
    void onlyTheHashOfAKeyIsStored() {
        ApiKeyService.CreatedKey created = apiKeys.create(Scope.WRITE, "hash-test");
        Integer plainCopies = jdbc.queryForObject(
                "SELECT count(*) FROM api_keys WHERE key_hash = ? OR key_prefix = ?",
                Integer.class, created.key(), created.key());
        assertThat(plainCopies).isZero();
    }

    @Test
    void healthCheckNeedsNoKeyAndEveryResponseHasARequestId() {
        Resp health = get("/actuator/health", null);
        assertThat(health.status()).isEqualTo(200);
        assertThat(health.header("X-Request-Id")).startsWith("req_");
    }
}
