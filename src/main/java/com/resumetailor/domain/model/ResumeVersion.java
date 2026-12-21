package com.resumetailor.domain.model;

import java.time.Instant;
import java.util.List;

/** jobKey = "{userId}#{jobId}", so ownership is part of the key. status: draft | exported. */
public record ResumeVersion(String jobKey, String versionId, String userId, String jobId, ResumeContent content,
                            String status, String pdfKey, Integer pages, List<String> dropped, Instant createdAt,
                            Instant updatedAt) {

    public static String keyFor(String userId, String jobId) {
        return userId + "#" + jobId;
    }
}
