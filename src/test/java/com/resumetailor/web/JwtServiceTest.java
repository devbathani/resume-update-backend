package com.resumetailor.web;

import com.resumetailor.config.AppProperties;
import com.resumetailor.integration.SecretProvider;
import com.resumetailor.web.auth.JwtService;
import com.resumetailor.web.auth.Principal;
import com.resumetailor.web.error.ApiException;
import com.resumetailor.web.error.ErrorCode;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtServiceTest {

    private static final Instant T0 = Instant.parse("2026-12-19T00:00:00Z");
    private static final String SECRET = "a-secret-that-is-at-least-32-bytes-long";

    static SecretProvider secrets(String value) {
        return new SecretProvider() {
            public String get(String name) {
                return value;
            }

            public Optional<String> find(String name) {
                return Optional.of(value);
            }

            public void evict(String name) {
            }
        };
    }

    private static JwtService service(String secret, Instant now) {
        AppProperties props = new AppProperties("test", new AppProperties.Aws("ap-south-1"),
                new AppProperties.Auth(Duration.ofDays(30), Duration.ofDays(90), "resume-tailor", List.of()),
                null, null, null, null, null, null);
        return new JwtService(secrets(secret), props, Clock.fixed(now, ZoneOffset.UTC));
    }

    @Test
    void tokenLastsThirtyDays() {
        JwtService.Issued issued = service(SECRET, T0).issue("u1", "a@b.co", "s1");
        assertThat(issued.expiresAt()).isEqualTo(T0.plus(Duration.ofDays(30)));
        Principal p = service(SECRET, T0.plus(Duration.ofDays(29))).verify(issued.token());
        assertThat(p).isEqualTo(new Principal("u1", "a@b.co", "s1"));
        assertThatThrownBy(() -> service(SECRET, T0.plus(Duration.ofDays(31))).verify(issued.token()))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code()).isEqualTo(ErrorCode.TOKEN_EXPIRED);
    }

    @Test
    void tokenFromAnotherSecretIsRejected() {
        String token = service("another-secret-that-is-at-least-32-bytes", T0).issue("u1", "a@b.co", "s1").token();
        assertThatThrownBy(() -> service(SECRET, T0).verify(token))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code()).isEqualTo(ErrorCode.UNAUTHORIZED);
    }

    @Test
    void shortSecretIsAConfigurationError() {
        assertThatThrownBy(() -> service("short", T0).issue("u1", "a@b.co", "s1"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code()).isEqualTo(ErrorCode.CONFIGURATION_ERROR);
    }
}
