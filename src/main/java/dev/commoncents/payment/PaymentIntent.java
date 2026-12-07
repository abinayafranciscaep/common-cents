package dev.commoncents.payment;

import java.time.Instant;
import java.util.List;

/** API view of a payment intent. Serialised as snake_case JSON, e.g. "customer_id". */
public record PaymentIntent(
        String id,
        String customerId,
        long amount,
        String currency,
        String status,
        String description,
        boolean riskFlagged,
        List<String> riskReasons,
        Instant createdAt,
        Instant confirmedAt,
        Instant updatedAt) {

    /** The status as an enum (not part of the JSON, because it is not a getter-style name). */
    public PaymentStatus state() {
        return PaymentStatus.valueOf(status.toUpperCase());
    }
}
