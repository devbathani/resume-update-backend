package com.resumetailor.integration;

import com.resumetailor.config.AppProperties;
import com.resumetailor.web.error.ApiException;
import com.resumetailor.web.error.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.ssm.SsmClient;
import software.amazon.awssdk.services.ssm.model.GetParameterRequest;
import software.amazon.awssdk.services.ssm.model.ParameterNotFoundException;
import software.amazon.awssdk.services.ssm.model.SsmException;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Local values (app.secrets.local.*) first when source is "local", then SSM SecureString parameters
 * under the prefix, cached for cache-ttl. The SSM client is created on first use, after SnapStart
 * restore, so no credentials or secret values are baked into the snapshot.
 */
@Component
public class DefaultSecretProvider implements SecretProvider {

    private static final Logger log = LoggerFactory.getLogger(DefaultSecretProvider.class);

    private record Cached(Optional<String> value, Instant expiresAt) {
    }

    private final boolean local;
    private final boolean useSsm;
    private final Map<String, String> localValues;
    private final String prefix;
    private final Duration ttl;
    private final Region region;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();
    private volatile SsmClient client;

    public DefaultSecretProvider(AppProperties props) {
        AppProperties.Secrets config = props.secrets();
        this.local = "local".equals(config.source());
        this.useSsm = !local || config.localFallbackToSsm();
        this.localValues = config.local() == null ? Map.of() : config.local();
        this.prefix = config.ssmPrefix();
        this.ttl = config.cacheTtl();
        this.region = Region.of(props.aws().region());
    }

    @Override
    public String get(String name) {
        return find(name).orElseThrow(() -> new ApiException(ErrorCode.CONFIGURATION_ERROR,
                "Secret '" + name + "' is not configured", "The server is missing its " + name
                + ". Add it to SSM (" + prefix + name + ") or .local/secrets.properties."));
    }

    @Override
    public Optional<String> find(String name) {
        if (local) {
            String value = localValues.get(name);
            if (value != null && !value.isBlank()) {
                return Optional.of(value.trim());
            }
        }
        if (!useSsm) {
            return Optional.empty();
        }
        Cached cached = cache.get(name);
        if (cached != null && cached.expiresAt().isAfter(Instant.now())) {
            return cached.value();
        }
        Optional<String> value = readSsm(name);
        cache.put(name, new Cached(value, Instant.now().plus(ttl)));
        return value;
    }

    @Override
    public void evict(String name) {
        cache.remove(name);
    }

    private Optional<String> readSsm(String name) {
        try {
            String value = client().getParameter(GetParameterRequest.builder()
                    .name(prefix + name).withDecryption(true).build()).parameter().value();
            return value == null || value.isBlank() ? Optional.empty() : Optional.of(value.trim());
        } catch (ParameterNotFoundException e) {
            return Optional.empty();
        } catch (SsmException | SdkClientException e) {
            // Locally there may be no AWS credentials at all; that just means "not configured".
            log.warn("SSM parameter read failed: name={} error={}", prefix + name, e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private SsmClient client() {
        SsmClient current = client;
        if (current == null) {
            synchronized (this) {
                if (client == null) {
                    client = SsmClient.builder().region(region)
                            .httpClientBuilder(UrlConnectionHttpClient.builder()).build();
                }
                current = client;
            }
        }
        return current;
    }
}
