package dev.commoncents.webhook;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class WebhookSignerTest {

    private static final String SECRET = "whsec_test";
    private static final String BODY = "{\"id\":\"evt_1\",\"type\":\"payment_intent.captured\"}";
    private static final long NOW = 1_700_000_000L;

    @Test
    void validSignatureVerifies() {
        String header = WebhookSigner.header(SECRET, NOW, BODY);
        assertThat(header).startsWith("t=" + NOW + ",v1=");
        assertThat(WebhookSigner.verify(SECRET, header, BODY, NOW + 10, 300)).isTrue();
    }

    @Test
    void tamperedBodyFails() {
        String header = WebhookSigner.header(SECRET, NOW, BODY);
        assertThat(WebhookSigner.verify(SECRET, header, BODY.replace("captured", "refunded"), NOW, 300)).isFalse();
    }

    @Test
    void wrongSecretFails() {
        String header = WebhookSigner.header(SECRET, NOW, BODY);
        assertThat(WebhookSigner.verify("whsec_other", header, BODY, NOW, 300)).isFalse();
    }

    @Test
    void oldTimestampIsRejectedAsAReplay() {
        String header = WebhookSigner.header(SECRET, NOW, BODY);
        assertThat(WebhookSigner.verify(SECRET, header, BODY, NOW + 301, 300)).isFalse();
    }

    @Test
    void forgedTimestampBreaksTheSignature() {
        // An attacker cannot just bump t= on an old delivery, because t is part of the signed data.
        String header = WebhookSigner.header(SECRET, NOW, BODY);
        String forged = header.replace("t=" + NOW, "t=" + (NOW + 1000));
        assertThat(WebhookSigner.verify(SECRET, forged, BODY, NOW + 1000, 300)).isFalse();
    }

    @Test
    void malformedHeadersFail() {
        assertThat(WebhookSigner.verify(SECRET, null, BODY, NOW, 300)).isFalse();
        assertThat(WebhookSigner.verify(SECRET, "garbage", BODY, NOW, 300)).isFalse();
        assertThat(WebhookSigner.verify(SECRET, "t=abc,v1=00", BODY, NOW, 300)).isFalse();
    }
}
