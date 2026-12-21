package com.resumetailor.domain.model;

import java.time.Instant;

/** kind: job | project. start/end are "YYYY-MM"; end null means present. Header fields come only from here. */
public record Role(String userId, String roleId, String company, String title, String kind, String location,
                   String start, String end, int bulletLimit, int sortOrder, Instant createdAt) {

    public boolean isProject() {
        return "project".equals(kind);
    }
}
