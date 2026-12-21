package com.resumetailor.domain.model;

import java.util.List;

/**
 * One line of the skills section, e.g. "Frontend: React.js, Next.js". Category names and their order
 * come from the user's own resume. added lists items the job description brought in (resume only).
 */
public record SkillGroup(String category, List<String> items, List<String> added) {

    public List<String> itemsOrEmpty() {
        return items == null ? List.of() : items;
    }

    public List<String> addedOrEmpty() {
        return added == null ? List.of() : added;
    }
}
