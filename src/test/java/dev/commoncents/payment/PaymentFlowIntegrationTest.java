package dev.commoncents.payment;

import com.fasterxml.jackson.databind.JsonNode;
import dev.commoncents.support.IntegrationTestBase;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PaymentFlowIntegrationTest extends IntegrationTestBase {

    @Test
    void happyPathCreatesBalancedLedgerEntries() {
        String customer = createCustomer();
        String pi = createIntent(customer, 2500);

        assertThat(post("/v1/payment_intents/" + pi + "/confirm", null).json().get("status").asText())
                .isEqualTo("confirmed");
        assertThat(post("/v1/payment_intents/" + pi + "/capture", null).json().get("status").asText())
                .isEqualTo("captured");

        Resp entries = get("/v1/payment_intents/" + pi + "/ledger_entries");
        assertThat(entries.status()).isEqualTo(200);
        assertThat(entries.json()).hasSize(2);
        assertThat(signedSum(entries.json())).isZero();

        assertThat(post("/v1/payment_intents/" + pi + "/refund", null).json().get("status").asText())
                .isEqualTo("refunded");
        entries = get("/v1/payment_intents/" + pi + "/ledger_entries");
        assertThat(entries.json()).hasSize(4);
        assertThat(signedSum(entries.json())).isZero();

        Resp recon = get("/v1/ledger/reconciliation");
        assertThat(recon.json().get("ok").asBoolean())
                .as("reconciliation problems: %s", recon.json().get("problems"))
                .isTrue();
    }

    @Test
    void illegalTransitionsAreRejectedWith409() {
        String pi = createIntent(createCustomer(), 1000);

        Resp captureTooEarly = post("/v1/payment_intents/" + pi + "/capture", null);
        assertThat(captureTooEarly.status()).isEqualTo(409);
        assertThat(captureTooEarly.json().at("/error/code").asText()).isEqualTo("invalid_state_transition");

        assertThat(post("/v1/payment_intents/" + pi + "/refund", null).status()).isEqualTo(409);
        assertThat(post("/v1/payment_intents/" + pi + "/cancel", null).status()).isEqualTo(200);
        assertThat(post("/v1/payment_intents/" + pi + "/confirm", null).status()).isEqualTo(409);

        // No money moved, so no ledger entries.
        assertThat(get("/v1/payment_intents/" + pi + "/ledger_entries").json()).isEmpty();
    }

    @Test
    void invalidInputIsRejected() {
        String customer = createCustomer();
        assertThat(post("/v1/payment_intents",
                "{\"customer_id\":\"" + customer + "\",\"amount\":0,\"currency\":\"usd\"}").status()).isEqualTo(400);
        assertThat(post("/v1/payment_intents",
                "{\"customer_id\":\"" + customer + "\",\"amount\":100,\"currency\":\"dollars\"}").status()).isEqualTo(400);
        assertThat(post("/v1/payment_intents",
                "{\"customer_id\":\"cus_missing\",\"amount\":100,\"currency\":\"usd\"}").status()).isEqualTo(404);
        assertThat(post("/v1/payment_intents", "{not json").status()).isEqualTo(400);
        assertThat(get("/v1/payment_intents/pi_does_not_exist").status()).isEqualTo(404);
    }

    @Test
    void retryingACaptureWithTheSameKeyReplaysInsteadOfChargingTwice() {
        String pi = createIntent(createCustomer(), 4200);
        post("/v1/payment_intents/" + pi + "/confirm", null);

        String key = newKey();
        Resp first = post("/v1/payment_intents/" + pi + "/capture", null, WRITE_KEY, key);
        Resp retry = post("/v1/payment_intents/" + pi + "/capture", null, WRITE_KEY, key);

        assertThat(first.status()).isEqualTo(200);
        assertThat(first.header("Idempotent-Replayed")).isEqualTo("false");
        assertThat(retry.status()).isEqualTo(200);
        assertThat(retry.header("Idempotent-Replayed")).isEqualTo("true");
        assertThat(retry.raw().body()).isEqualTo(first.raw().body());

        Integer journals = jdbc.queryForObject(
                "SELECT count(*) FROM ledger_journals WHERE payment_intent_id = ?", Integer.class, pi);
        assertThat(journals).isEqualTo(1);
    }

    @Test
    void customersUseTheNewDisplayNameColumn() {
        Resp created = post("/v1/customers", "{\"display_name\":\"Ada Lovelace\",\"email\":\"ada@example.com\"}");
        assertThat(created.status()).isEqualTo(201);
        String id = created.json().get("id").asText();
        assertThat(get("/v1/customers/" + id).json().get("display_name").asText()).isEqualTo("Ada Lovelace");
    }

    private static long signedSum(JsonNode entries) {
        long sum = 0;
        for (JsonNode e : entries) {
            long amount = e.get("amount").asLong();
            sum += "DEBIT".equals(e.get("direction").asText()) ? amount : -amount;
        }
        return sum;
    }
}
