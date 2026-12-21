package com.resumetailor.domain.model;

import java.time.Instant;

/** outcome: no_reply | rejected | call | interview | offer. */
public record Application(String userId, String applicationId, String jobId, String resumeVersionId, String jobTitle,
                          String company, String appliedOn, boolean referral, String referrer, String outcome,
                          String notes, Instant createdAt, Instant updatedAt) {
}
