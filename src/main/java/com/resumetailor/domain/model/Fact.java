package com.resumetailor.domain.model;

import java.time.Instant;
import java.util.List;

/** source: resume | answer | manual. Only confirmed facts can back a bullet or prove a skill. */
public record Fact(String userId, String factId, String roleId, String text, List<String> skills, String metric,
                   String source, boolean confirmed, WorkStory story, Instant createdAt, Instant updatedAt) {

    public List<String> skillsOrEmpty() {
        return skills == null ? List.of() : skills;
    }

    public boolean hasStory() {
        return story != null && !story.isEmpty();
    }
}
