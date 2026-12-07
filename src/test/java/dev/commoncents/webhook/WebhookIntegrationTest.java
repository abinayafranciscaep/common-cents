package dev.commoncents.webhook;

import com.sun.net.httpserver.HttpServer;
import dev.commoncents.support.IntegrationTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class WebhookIntegrationTest extends IntegrationTestBase {

    private record Received(String signature, String body) {}

    private HttpServer server;
    private String endpointId;

    @AfterEach
    void tearDown() {
        if (endpointId != null) {
            // Stop this endpoint receiving events produced by other tests.
            jdbc.update("UPDATE webhook_endpoints SET enabled = false WHERE id = ?", endpointId);
        }
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void eventsAreDeliveredWithAValidSignature() throws IOException {
        List<Received> received = new CopyOnWriteArrayList<>();
        String url = startReceiver(200, received, new AtomicInteger());
        Resp endpoint = post("/v1/webhook_endpoints", "{\"url\":\"" + url + "\"}");
        assertThat(endpoint.status()).isEqualTo(201);
        endpointId = endpoint.json().get("id").asText();
        String secret = endpoint.json().get("secret").asText();

        String pi = createIntent(createCustomer(), 1234);

        await(Duration.ofSeconds(10), () -> received.stream().anyMatch(r -> r.body().contains(pi)));
        Received delivery = received.stream().filter(r -> r.body().contains(pi)).findFirst().orElseThrow();

        assertThat(delivery.body()).contains("\"type\":\"payment_intent.created\"");
        assertThat(WebhookSigner.verify(secret, delivery.signature(), delivery.body(),
                Instant.now().getEpochSecond(), 300)).isTrue();
        assertThat(WebhookSigner.verify("whsec_wrong", delivery.signature(), delivery.body(),
                Instant.now().getEpochSecond(), 300)).isFalse();
    }

    @Test
    void failedDeliveriesAreRetriedThenMarkedFailed() throws IOException {
        AtomicInteger hits = new AtomicInteger();
        String url = startReceiver(500, new CopyOnWriteArrayList<>(), hits);
        endpointId = post("/v1/webhook_endpoints", "{\"url\":\"" + url + "\"}").json().get("id").asText();

        createCustomer(); // produces a customer.created event for this endpoint

        // max-attempts is 3 in tests, with ~100-500 ms backoff between tries.
        await(Duration.ofSeconds(15), () -> "FAILED".equals(jdbc.queryForObject(
                "SELECT status FROM webhook_deliveries WHERE endpoint_id = ? ORDER BY id LIMIT 1",
                String.class, endpointId)));
        Integer attempts = jdbc.queryForObject(
                "SELECT attempts FROM webhook_deliveries WHERE endpoint_id = ? ORDER BY id LIMIT 1",
                Integer.class, endpointId);
        assertThat(attempts).isEqualTo(3);
        assertThat(hits.get()).isGreaterThanOrEqualTo(3);
    }

    @Test
    void retriesSucceedOnceTheReceiverRecovers() throws IOException {
        AtomicInteger hits = new AtomicInteger();
        List<Received> received = new CopyOnWriteArrayList<>();
        // Fails the first request, then succeeds.
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            int status = hits.incrementAndGet() == 1 ? 503 : 200;
            if (status == 200) {
                received.add(new Received(exchange.getRequestHeaders().getFirst(WebhookSigner.HEADER), body));
            }
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/hook";
        endpointId = post("/v1/webhook_endpoints", "{\"url\":\"" + url + "\"}").json().get("id").asText();

        createCustomer();

        await(Duration.ofSeconds(10), () -> !received.isEmpty());
        await(Duration.ofSeconds(5), () -> "SUCCEEDED".equals(jdbc.queryForObject(
                "SELECT status FROM webhook_deliveries WHERE endpoint_id = ? ORDER BY id LIMIT 1",
                String.class, endpointId)));
        assertThat(hits.get()).isGreaterThanOrEqualTo(2);
    }

    private String startReceiver(int status, List<Received> received, AtomicInteger hits) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", exchange -> {
            hits.incrementAndGet();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            received.add(new Received(exchange.getRequestHeaders().getFirst(WebhookSigner.HEADER), body));
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/hook";
    }
}
