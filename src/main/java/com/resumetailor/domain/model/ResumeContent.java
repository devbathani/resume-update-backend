package com.resumetailor.domain.model;

import java.util.List;

/**
 * Company, title and dates in roles are copied from RtRoles, never from model output. skillGroups is the
 * skills section; skills is the flat list older versions used and is kept only to read them.
 * summaryAdded lists job keywords the summary uses that nothing in the user's resume mentions.
 */
public record ResumeContent(String summary, List<CheckResult> summaryChecks, List<ResumeRole> roles,
                           List<String> skills, List<String> notes, List<SkillGroup> skillGroups,
                           List<String> summaryAdded) {

    public List<SkillGroup> skillGroupsOrEmpty() {
        return skillGroups == null ? List.of() : skillGroups;
    }

    public record ResumeRole(String roleId, String company, String title, String kind, String location, String start,
                             String end, List<Bullet> bullets) {
    }
}
