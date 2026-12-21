package com.resumetailor.repository;

import java.util.List;

/**
 * DynamoDB tables (TECHNICAL_PLAN.md §7). serverless.yml defines the same tables for AWS;
 * {@link com.resumetailor.config.LocalTableInitializer} creates them in DynamoDB Local.
 * Every item stores its keys as top-level attributes and the whole record as JSON in {@code data}.
 */
public final class Tables {

    /** sortKey is null for a partition-key-only table. ttl is the TTL attribute, if any. */
    public record Spec(String suffix, String partitionKey, String sortKey, String ttl) {
    }

    public static final Spec USERS = new Spec("Users", "email", null, null);
    public static final Spec SESSIONS = new Spec("Sessions", "sessionId", null, "expiresAt");
    public static final Spec PROFILE = new Spec("Profile", "userId", null, null);
    public static final Spec ROLES = new Spec("Roles", "userId", "roleId", null);
    public static final Spec FACTS = new Spec("Facts", "userId", "factId", null);
    public static final Spec SKILLS = new Spec("Skills", "userId", "slug", null);
    public static final Spec JOBS = new Spec("Jobs", "userId", "jobId", null);
    public static final Spec RESUME_VERSIONS = new Spec("ResumeVersions", "jobKey", "versionId", null);
    public static final Spec APPLICATIONS = new Spec("Applications", "userId", "applicationId", null);
    public static final Spec AI_RUNS = new Spec("AiRuns", "userId", "runId", "expiresAt");

    public static final List<Spec> ALL = List.of(
            USERS, SESSIONS, PROFILE, ROLES, FACTS, SKILLS, JOBS, RESUME_VERSIONS, APPLICATIONS, AI_RUNS);

    private Tables() {
    }

    public static String name(String prefix, Spec spec) {
        return prefix + spec.suffix();
    }
}
