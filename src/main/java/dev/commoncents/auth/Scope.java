package dev.commoncents.auth;

/** What an API key may do. READ keys can only GET; WRITE keys can do everything. */
public enum Scope {
    READ,
    WRITE;

    public boolean allows(String httpMethod) {
        boolean readOnlyMethod = "GET".equals(httpMethod) || "HEAD".equals(httpMethod);
        return this == WRITE || readOnlyMethod;
    }
}
