package dev.commoncents.auth;

/** The authenticated caller for the current request. */
public record ApiKeyPrincipal(long id, String prefix, Scope scope) {}
