package com.resumetailor.domain.model;

import java.time.Instant;
import java.util.List;

/**
 * Contact details stay here and are added only when the PDF is rendered (never sent to the model).
 * summary and skillGroups are copied from the imported resume; skillGroups keeps its categories in order.
 */
public record Profile(String userId, String name, String email, String phone, String location, List<String> links,
                      List<Education> education, List<String> neverSend, Instant updatedAt, String summary,
                      List<SkillGroup> skillGroups) {

    public record Education(String school, String degree, String start, String end, String detail) {
    }

    public static Profile empty(String userId) {
        return new Profile(userId, null, null, null, null, List.of(), List.of(), List.of(), null, null, List.of());
    }

    public List<SkillGroup> skillGroupsOrEmpty() {
        return skillGroups == null ? List.of() : skillGroups;
    }

    /** The redactor needs a name and at least one contact before any resume text reaches the model. */
    public boolean hasIdentity() {
        return name != null && !name.isBlank()
                && ((email != null && !email.isBlank()) || (phone != null && !phone.isBlank()));
    }
}
