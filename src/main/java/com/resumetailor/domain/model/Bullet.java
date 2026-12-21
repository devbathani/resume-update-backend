package com.resumetailor.domain.model;

import java.util.List;

/** rank orders bullets for the one-page fitter (lowest is dropped first). */
public record Bullet(String id, String text, List<String> factIds, boolean isDesign, List<CheckResult> checks,
                     boolean needsEdit, double rank) {

    public List<String> factIdsOrEmpty() {
        return factIds == null ? List.of() : factIds;
    }

    public boolean passes() {
        return checks != null && checks.stream().allMatch(CheckResult::ok);
    }
}
