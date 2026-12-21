package com.resumetailor.domain.model;

import java.time.Instant;
import java.util.List;

/**
 * source: text | image | link. status: new | analyzing | needs_paste | questions | ready | failed.
 * revision changes when the input changes (new analysis); version is the optimistic-lock counter.
 */
public record Job(String userId, String jobId, String source, String rawText, String s3Key, String url, String title,
                  String company, List<Requirement> requirements, List<String> keyPhrases, Integer yearsRequired,
                  String status, long revision, long version, String lastRunId, String error, Instant createdAt,
                  Instant updatedAt) {

    public List<Requirement> requirementsOrEmpty() {
        return requirements == null ? List.of() : requirements;
    }

    public Job withStatus(String newStatus, String newError, Instant now) {
        return new Job(userId, jobId, source, rawText, s3Key, url, title, company, requirements, keyPhrases,
                yearsRequired, newStatus, revision, version + 1, lastRunId, newError, createdAt, now);
    }

    public Job withRequirements(List<Requirement> newRequirements, String newStatus, Instant now) {
        return new Job(userId, jobId, source, rawText, s3Key, url, title, company, newRequirements, keyPhrases,
                yearsRequired, newStatus, revision, version + 1, lastRunId, error, createdAt, now);
    }
}
