package dev.commoncents.idempotency;

import dev.commoncents.support.IntegrationTestBase;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The headline test: fire 100 identical requests at the same instant and prove that exactly
 * one charge happens.
 */
class IdempotencyConcurrencyTest extends IntegrationTestBase {

    private static final int PARALLEL_REQUESTS = 100;

    @Test
    void hundredConcurrentCreatesWithOneKeyProduceExactlyOneIntent() throws Exception {
        String customer = createCustomer();
        String key = newKey();
        String body = "{\"customer_id\":\"" + customer + "\",\"amount\":5000,\"currency\":\"usd\"}";

        List<Resp> responses = fireConcurrently(i -> post("/v1/payment_intents", body, WRITE_KEY, key));

        assertThat(responses).allSatisfy(r -> assertThat(r.status()).isEqualTo(201));
        assertThat(responses.stream().map(r -> r.json().get("id").asText()).distinct()).hasSize(1);
        assertThat(responses.stream().filter(r -> "false".equals(r.header("Idempotent-Replayed")))).hasSize(1);

        Integer rows = jdbc.queryForObject(
                "SELECT count(*) FROM payment_intents WHERE customer_id = ?", Integer.class, customer);
        assertThat(rows).isEqualTo(1);
    }

    @Test
    void hundredConcurrentCapturesWithOneKeyPostExactlyOneLedgerJournal() throws Exception {
        String pi = createIntent(createCustomer(), 7777);
        post("/v1/payment_intents/" + pi + "/confirm", null);
        String key = newKey();

        List<Resp> responses = fireConcurrently(i -> post("/v1/payment_intents/" + pi + "/capture", null, WRITE_KEY, key));

        assertThat(responses).allSatisfy(r -> assertThat(r.status()).isEqualTo(200));
        assertThat(responses.stream().map(r -> r.raw().body()).distinct()).hasSize(1);
        assertExactlyOneCaptureJournal(pi);
    }

    @Test
    void hundredConcurrentCapturesWithDifferentKeysStillChargeOnce() throws Exception {
        // Different keys bypass idempotency entirely; the row lock + state machine must still hold.
        String pi = createIntent(createCustomer(), 3100);
        post("/v1/payment_intents/" + pi + "/confirm", null);

        List<Resp> responses = fireConcurrently(i -> post("/v1/payment_intents/" + pi + "/capture", null, WRITE_KEY, newKey()));

        Map<Integer, Long> byStatus = responses.stream()
                .collect(Collectors.groupingBy(Resp::status, Collectors.counting()));
        assertThat(byStatus).containsEntry(200, 1L).containsEntry(409, (long) PARALLEL_REQUESTS - 1);
        assertExactlyOneCaptureJournal(pi);
    }

    @Test
    void reusingAKeyWithADifferentBodyIsRejected() {
        String customer = createCustomer();
        String key = newKey();
        Resp first = post("/v1/payment_intents",
                "{\"customer_id\":\"" + customer + "\",\"amount\":100,\"currency\":\"usd\"}", WRITE_KEY, key);
        Resp second = post("/v1/payment_intents",
                "{\"customer_id\":\"" + customer + "\",\"amount\":999,\"currency\":\"usd\"}", WRITE_KEY, key);

        assertThat(first.status()).isEqualTo(201);
        assertThat(second.status()).isEqualTo(422);
        assertThat(second.json().at("/error/code").asText()).isEqualTo("idempotency_key_reused");
    }

    @Test
    void keyOrderAndWhitespaceDoNotCountAsADifferentBody() {
        String customer = createCustomer();
        String key = newKey();
        Resp first = post("/v1/payment_intents",
                "{\"customer_id\":\"" + customer + "\",\"amount\":100,\"currency\":\"usd\"}", WRITE_KEY, key);
        Resp second = post("/v1/payment_intents",
                "{ \"currency\": \"usd\",  \"amount\": 100, \"customer_id\": \"" + customer + "\" }", WRITE_KEY, key);

        assertThat(second.status()).isEqualTo(201);
        assertThat(second.header("Idempotent-Replayed")).isEqualTo("true");
        assertThat(second.json().get("id").asText()).isEqualTo(first.json().get("id").asText());
    }

    private void assertExactlyOneCaptureJournal(String pi) {
        Integer journals = jdbc.queryForObject(
                "SELECT count(*) FROM ledger_journals WHERE payment_intent_id = ? AND kind = 'CAPTURE'",
                Integer.class, pi);
        Integer entries = jdbc.queryForObject(
                "SELECT count(*) FROM ledger_entries e JOIN ledger_journals j ON j.id = e.journal_id "
                        + "WHERE j.payment_intent_id = ?", Integer.class, pi);
        assertThat(journals).isEqualTo(1);
        assertThat(entries).isEqualTo(2);
    }

    /** Starts all requests together behind a latch so they genuinely race. */
    private List<Resp> fireConcurrently(Function<Integer, Resp> request) throws Exception {
        CountDownLatch ready = new CountDownLatch(PARALLEL_REQUESTS);
        CountDownLatch go = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(PARALLEL_REQUESTS)) {
            List<Future<Resp>> futures = new ArrayList<>();
            for (int i = 0; i < PARALLEL_REQUESTS; i++) {
                final int n = i;
                Callable<Resp> task = () -> {
                    ready.countDown();
                    go.await();
                    return request.apply(n);
                };
                futures.add(pool.submit(task));
            }
            ready.await();
            go.countDown();
            List<Resp> results = new ArrayList<>();
            for (Future<Resp> f : futures) {
                results.add(f.get());
            }
            return results;
        }
    }
}
