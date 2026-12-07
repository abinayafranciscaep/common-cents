package dev.commoncents.risk;

import dev.commoncents.support.IntegrationTestBase;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RiskRulesIntegrationTest extends IntegrationTestBase {

    @Test
    void largeAmountsAreFlaggedForReview() {
        String pi = createIntent(createCustomer(), 600_000);
        Resp confirmed = post("/v1/payment_intents/" + pi + "/confirm", null);
        assertThat(confirmed.json().get("status").asText()).isEqualTo("confirmed");
        assertThat(confirmed.json().get("risk_flagged").asBoolean()).isTrue();
    }

    @Test
    void veryLargeAmountsAreBlockedAndCannotBeCaptured() {
        String pi = createIntent(createCustomer(), 6_000_000);
        Resp confirmed = post("/v1/payment_intents/" + pi + "/confirm", null);
        assertThat(confirmed.json().get("status").asText()).isEqualTo("blocked");
        assertThat(post("/v1/payment_intents/" + pi + "/capture", null).status()).isEqualTo(409);
    }

    @Test
    void tooManyConfirmationsPerMinuteFromOneCustomerAreBlocked() {
        String customer = createCustomer();
        for (int i = 0; i < 5; i++) {
            String pi = createIntent(customer, 1000);
            assertThat(post("/v1/payment_intents/" + pi + "/confirm", null).json().get("status").asText())
                    .isEqualTo("confirmed");
        }
        String sixth = createIntent(customer, 1000);
        Resp blocked = post("/v1/payment_intents/" + sixth + "/confirm", null);
        assertThat(blocked.json().get("status").asText()).isEqualTo("blocked");
        assertThat(blocked.json().get("risk_reasons").get(0).asText()).startsWith("velocity");
    }
}
