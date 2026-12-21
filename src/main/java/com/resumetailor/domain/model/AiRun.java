package com.resumetailor.domain.model;

import tools.jackson.databind.JsonNode;

import java.time.Instant;

/**
 * kind: profile-import | job-analyze | resume-generate. status: queued | running | done | failed.
 * expiresAt is epoch seconds (TTL, 1 day).
 */
public record AiRun(String userId, String runId, String kind, String refId, String status, String stage,
                    long revision, JsonNode input, JsonNode result, RunError error, Instant createdAt,
                    Instant updatedAt, long expiresAt) {

    public record RunError(String code, String message) {
    }

    public boolean isActive() {
        return "queued".equals(status) || "running".equals(status);
    }
}
