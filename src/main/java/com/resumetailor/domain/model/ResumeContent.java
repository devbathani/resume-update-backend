package com.resumetailor.domain.model;

import java.util.List;

/** Company, title and dates in roles are copied from RtRoles, never from model output. */
public record ResumeContent(String summary, List<CheckResult> summaryChecks, List<ResumeRole> roles,
                           List<String> skills, List<String> notes) {

    public record ResumeRole(String roleId, String company, String title, String kind, String location, String start,
                             String end, List<Bullet> bullets) {
    }
}
