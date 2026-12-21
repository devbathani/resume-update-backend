package com.resumetailor.domain.model;

import java.util.List;

/**
 * One JD requirement with its match. priority: must | nice. status: proven | unknown | gap.
 * matchedBy: skill (code), model (Match step, checked by code), answer, or null.
 */
public record Requirement(String id, String text, String priority, List<String> skills, String status,
                          List<String> factIds, List<String> questions, String suggestedRoleId, boolean skipped,
                          String matchedBy) {

    public List<String> skillsOrEmpty() {
        return skills == null ? List.of() : skills;
    }

    public List<String> factIdsOrEmpty() {
        return factIds == null ? List.of() : factIds;
    }

    public boolean isMust() {
        return "must".equals(priority);
    }

    public Requirement withMatch(String newStatus, List<String> newFactIds, String newMatchedBy) {
        return new Requirement(id, text, priority, skills, newStatus, newFactIds, questions, suggestedRoleId, skipped,
                newMatchedBy);
    }

    public Requirement withQuestions(List<String> newQuestions, String roleId) {
        return new Requirement(id, text, priority, skills, status, factIds, newQuestions, roleId, skipped, matchedBy);
    }

    public Requirement withSkipped(boolean value) {
        return new Requirement(id, text, priority, skills, status, factIds, questions, suggestedRoleId, value,
                matchedBy);
    }
}
