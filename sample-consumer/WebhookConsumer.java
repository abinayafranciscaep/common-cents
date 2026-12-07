import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A sample webhook receiver: what a Common Cents customer would run on their side.
 * Single file, no dependencies. Run it with:  java WebhookConsumer.java
 *
 * For every POST to /webhooks it:
 *   1. checks the CommonCents-Signature header (HMAC-SHA256 over "timestamp.body"), compared in constant time
 *   2. rejects deliveries whose timestamp is more than 5 minutes old (replay protection)
 *   3. ignores event IDs it has already processed (Common Cents delivers at-least-once, so duplicates happen)
 *
 * Environment variables:
 *   WEBHOOK_SECRET  the endpoint secret (must match Common Cents')       default: whsec_dev_secret_change_me
 *   PORT            port to listen on                                  default: 9000
 *   FAIL_RATE       0.0-1.0, fraction of requests to answer with 500   default: 0 (use it to watch retries)
 */
public class WebhookConsumer {

    static final long TOLERANCE_SECONDS = 300;
    static final Pattern EVENT_ID = Pattern.compile("\"id\"\\s*:\\s*\"(evt_[A-Za-z0-9]+)\"");
    static final Pattern EVENT_TYPE = Pattern.compile("\"type\"\\s*:\\s*\"([a-z_.]+)\"");

    /** Event IDs already processed. A real system would store these in its database. */
    static final Map<String, Long> processed = new ConcurrentHashMap<>();

    public static void main(String[] args) throws IOException {
        String secret = env("WEBHOOK_SECRET", "whsec_dev_secret_change_me");
        int port = Integer.parseInt(env("PORT", "9000"));
        double failRate = Double.parseDouble(env("FAIL_RATE", "0"));

        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/webhooks", exchange -> handle(exchange, secret, failRate));
        server.createContext("/health", exchange -> respond(exchange, 200, "ok"));
        server.setExecutor(Executors.newFixedThreadPool(4));
        server.start();
        log("Listening on :" + port + "/webhooks (fail rate " + failRate + ")");
    }

    static void handle(HttpExchange exchange, String secret, double failRate) throws IOException {
        if (!"POST".equals(exchange.getRequestMethod())) {
            respond(exchange, 405, "method not allowed");
            return;
        }
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String signature = exchange.getRequestHeaders().getFirst("CommonCents-Signature");

        Verdict verdict = verify(secret, signature, body, Instant.now().getEpochSecond());
        if (verdict != Verdict.OK) {
            log("REJECTED (" + verdict + ")");
            respond(exchange, 400, "rejected: " + verdict);
            return;
        }

        String eventId = find(EVENT_ID, body);
        String type = find(EVENT_TYPE, body);
        if (eventId == null) {
            respond(exchange, 400, "no event id");
            return;
        }

        if (failRate > 0 && ThreadLocalRandom.current().nextDouble() < failRate) {
            log("Simulating a crash for " + eventId + " -> 500 (Common Cents will retry)");
            respond(exchange, 500, "simulated failure");
            return;
        }

        if (processed.putIfAbsent(eventId, System.currentTimeMillis()) != null) {
            log("Duplicate " + eventId + " ignored (already processed)");
            respond(exchange, 200, "duplicate ignored");
            return;
        }

        log("OK " + type + " " + eventId);
        respond(exchange, 200, "ok");
    }

    enum Verdict { OK, MISSING_SIGNATURE, MALFORMED_SIGNATURE, TIMESTAMP_TOO_OLD, BAD_SIGNATURE }

    static Verdict verify(String secret, String header, String body, long nowSeconds) {
        if (header == null || header.isBlank()) {
            return Verdict.MISSING_SIGNATURE;
        }
        Long t = null;
        String v1 = null;
        for (String part : header.split(",")) {
            String[] kv = part.trim().split("=", 2);
            if (kv.length != 2) continue;
            if (kv[0].equals("t")) {
                try {
                    t = Long.parseLong(kv[1]);
                } catch (NumberFormatException e) {
                    return Verdict.MALFORMED_SIGNATURE;
                }
            } else if (kv[0].equals("v1")) {
                v1 = kv[1];
            }
        }
        if (t == null || v1 == null) {
            return Verdict.MALFORMED_SIGNATURE;
        }
        if (Math.abs(nowSeconds - t) > TOLERANCE_SECONDS) {
            return Verdict.TIMESTAMP_TOO_OLD;
        }
        String expected = hmacHex(secret, t + "." + body);
        boolean same = MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), v1.getBytes(StandardCharsets.UTF_8));
        return same ? Verdict.OK : Verdict.BAD_SIGNATURE;
    }

    static String hmacHex(String secret, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static String find(Pattern pattern, String body) {
        Matcher m = pattern.matcher(body);
        return m.find() ? m.group(1) : null;
    }

    static void respond(HttpExchange exchange, int status, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    static void log(String message) {
        System.out.println(Instant.now() + " [consumer] " + message);
    }
}
