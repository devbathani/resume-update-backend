package com.resumetailor.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;
import java.util.Map;

@ConfigurationProperties("app")
public record AppProperties(String stage, Aws aws, Auth auth, Secrets secrets, Dynamo dynamo, Storage storage,
                            Runs runs, Ai ai, Links links) {

    public record Aws(String region) {
    }

    /** signupAllowedEmails empty means anyone can sign up. */
    public record Auth(Duration accessTokenTtl, Duration refreshTokenTtl, String issuer,
                       List<String> signupAllowedEmails) {
    }

    /**
     * source "ssm": SecureString parameters under ssmPrefix. source "local": values from {@code local}
     * first, then SSM when localFallbackToSsm (so one parameter serves local and AWS).
     */
    public record Secrets(String source, String ssmPrefix, Duration cacheTtl, Map<String, String> local,
                          boolean localFallbackToSsm) {
    }

    /** endpoint is set only for DynamoDB Local. */
    public record Dynamo(String endpoint, String tablePrefix) {
    }

    /** mode "s3" (bucket) or "local" (files under localDir, served by the API with signed URLs). */
    public record Storage(String mode, String bucket, String localDir) {
    }

    /** mode "sqs" (queueUrl, worker Lambda) or "local" (in-process executor). */
    public record Runs(String mode, String queueUrl, Duration staleAfter) {
    }

    /** provider "kimi" or "fake" (deterministic, for local runs without a key and for tests). */
    public record Ai(String provider, String model, String baseUrl, Duration timeout, String reasoningEffort) {
    }

    public record Links(Duration timeout, long maxBytes) {
    }
}
