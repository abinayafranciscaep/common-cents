package dev.commoncents.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * Base class for integration tests: the real app on a random port, talking to a real
 * PostgreSQL 16 started once in Docker by Testcontainers and shared by all test classes.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "commoncents.dev.write-key=" + IntegrationTestBase.WRITE_KEY,
                "commoncents.dev.read-key=" + IntegrationTestBase.READ_KEY,
                "commoncents.rate-limit.capacity=100000",
                "commoncents.rate-limit.refill-per-second=100000",
                "commoncents.webhooks.poll-interval-ms=100",
                "commoncents.webhooks.base-backoff-ms=100",
                "commoncents.webhooks.max-backoff-ms=500",
                "commoncents.webhooks.max-attempts=3",
                "spring.datasource.hikari.maximum-pool-size=30"
        })
public abstract class IntegrationTestBase {

    public static final String WRITE_KEY = "cc_test_integration_write_key_000000000";
    public static final String READ_KEY = "cc_test_integration_read_key_0000000000";

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    protected static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @LocalServerPort
    protected int port;

    @Autowired
    protected JdbcTemplate jdbc;

    @Autowired
    protected ObjectMapper mapper;

    /** A response with its JSON body already parsed. */
    public record Resp(int status, JsonNode json, HttpResponse<String> raw) {
        public String header(String name) {
            return raw.headers().firstValue(name).orElse(null);
        }
    }

    protected Resp post(String path, String jsonBody, String apiKey, String idempotencyKey) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/json")
                .POST(jsonBody == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(jsonBody));
        if (apiKey != null) {
            b.header("Authorization", "Bearer " + apiKey);
        }
        if (idempotencyKey != null) {
            b.header("Idempotency-Key", idempotencyKey);
        }
        return send(b.build());
    }

    protected Resp post(String path, String jsonBody) {
        return post(path, jsonBody, WRITE_KEY, null);
    }

    protected Resp get(String path, String apiKey) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(30))
                .GET();
        if (apiKey != null) {
            b.header("Authorization", "Bearer " + apiKey);
        }
        return send(b.build());
    }

    protected Resp get(String path) {
        return get(path, WRITE_KEY);
    }

    private Resp send(HttpRequest request) {
        try {
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            String body = response.body();
            JsonNode json = (body == null || body.isBlank()) ? null : mapper.readTree(body);
            return new Resp(response.statusCode(), json, response);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    protected String createCustomer() {
        Resp r = post("/v1/customers", "{\"display_name\":\"Test Customer\",\"email\":\"test@example.com\"}");
        if (r.status() != 201) {
            throw new AssertionError("customer creation failed: " + r.status() + " " + r.json());
        }
        return r.json().get("id").asText();
    }

    protected String createIntent(String customerId, long amount) {
        Resp r = post("/v1/payment_intents",
                "{\"customer_id\":\"" + customerId + "\",\"amount\":" + amount + ",\"currency\":\"usd\"}");
        if (r.status() != 201) {
            throw new AssertionError("intent creation failed: " + r.status() + " " + r.json());
        }
        return r.json().get("id").asText();
    }

    protected static String newKey() {
        return UUID.randomUUID().toString();
    }

    /** Polls until the condition is true or the timeout passes. */
    protected static void await(Duration timeout, BooleanSupplier condition) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
            }
        }
        throw new AssertionError("Condition not met within " + timeout);
    }
}
