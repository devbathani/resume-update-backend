package com.resumetailor.integration;

import java.util.Optional;

/** Reads a named secret, e.g. "jwt-secret" or "kimi-api-key". */
public interface SecretProvider {

    String JWT_SECRET = "jwt-secret";
    String KIMI_API_KEY = "kimi-api-key";
    String FIRECRAWL_API_KEY = "firecrawl-api-key";

    /** @throws com.resumetailor.web.error.ApiException with CONFIGURATION_ERROR when missing */
    String get(String name);

    /** Empty when the secret is not configured (for optional integrations). */
    Optional<String> find(String name);

    /** Drops a cached value, e.g. after a provider rejects a key with 401. */
    void evict(String name);
}
