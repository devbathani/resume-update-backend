package com.resumetailor.domain.model;

import java.util.List;

/**
 * rank orders bullets for the one-page fitter (lowest is dropped first). added lists job keywords the
 * rewrite put in that the source bullet did not have, so the user can check each one.
 */
public record Bullet(String id, String text, List<String> factIds, boolean isDesign, List<CheckResult> checks,
                     boolean needsEdit, double rank, List<String> added) {

    public List<String> factIdsOrEmpty() {
        return factIds == null ? List.of() : factIds;
    }

    public List<String> addedOrEmpty() {
        return added == null ? List.of() : added;
    }

    public boolean passes() {
        return checks != null && checks.stream().allMatch(CheckResult::ok);
    }
}
