package dev.commoncents.customer;

import java.time.Instant;

public record Customer(String id, String displayName, String email, Instant createdAt) {}
