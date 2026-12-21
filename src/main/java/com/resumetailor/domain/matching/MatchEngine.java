package com.resumetailor.domain.matching;

import com.resumetailor.domain.model.Fact;
import com.resumetailor.domain.model.Requirement;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Code-first matching (TECHNICAL_PLAN.md §5). A requirement is proven only by confirmed facts:
 * by skill, or by facts the model or an answer linked (re-checked here every time). It is a gap
 * when every skill it needs is marked "not used". Everything else is unknown.
 */
public final class MatchEngine {

    public static final String PROVEN = "proven";
    public static final String UNKNOWN = "unknown";
    public static final String GAP = "gap";

    public record Coverage(int mustProven, int mustTotal, int niceProven, int niceTotal, int unknown, int gaps) {
    }

    private MatchEngine() {
    }

    public static Map<String, List<String>> confirmedFactsBySkill(List<Fact> facts) {
        Map<String, List<String>> bySkill = new HashMap<>();
        for (Fact fact : facts) {
            if (!fact.confirmed()) {
                continue;
            }
            for (String skill : fact.skillsOrEmpty()) {
                bySkill.computeIfAbsent(skill, k -> new ArrayList<>()).add(fact.factId());
            }
        }
        return bySkill;
    }

    public static Requirement apply(Requirement req, Map<String, Fact> factsById, Map<String, List<String>> bySkill,
                                    Set<String> notUsed) {
        // Links from the model or an answer survive only while those facts exist and are confirmed.
        if (("model".equals(req.matchedBy()) || "answer".equals(req.matchedBy())) && !req.factIdsOrEmpty().isEmpty()) {
            List<String> valid = req.factIdsOrEmpty().stream()
                    .filter(id -> factsById.containsKey(id) && factsById.get(id).confirmed()).toList();
            if (!valid.isEmpty()) {
                return req.withMatch(PROVEN, valid, req.matchedBy());
            }
        }
        Set<String> proving = new LinkedHashSet<>();
        for (String skill : req.skillsOrEmpty()) {
            List<String> ids = bySkill.get(skill);
            if (ids != null) {
                proving.addAll(ids);
            }
        }
        if (!proving.isEmpty()) {
            return req.withMatch(PROVEN, proving.stream().limit(3).toList(), "skill");
        }
        if (!req.skillsOrEmpty().isEmpty() && notUsed.containsAll(req.skillsOrEmpty())) {
            return req.withMatch(GAP, List.of(), null);
        }
        return req.withMatch(UNKNOWN, List.of(), null);
    }

    public static List<Requirement> applyAll(List<Requirement> requirements, List<Fact> facts, Set<String> notUsed) {
        Map<String, Fact> byId = new HashMap<>();
        facts.forEach(f -> byId.put(f.factId(), f));
        Map<String, List<String>> bySkill = confirmedFactsBySkill(facts);
        return requirements.stream().map(r -> apply(r, byId, bySkill, notUsed)).toList();
    }

    public static Coverage coverage(List<Requirement> requirements) {
        int mustProven = 0, mustTotal = 0, niceProven = 0, niceTotal = 0, unknown = 0, gaps = 0;
        for (Requirement r : requirements) {
            boolean proven = PROVEN.equals(r.status());
            if (r.isMust()) {
                mustTotal++;
                if (proven) {
                    mustProven++;
                }
            } else {
                niceTotal++;
                if (proven) {
                    niceProven++;
                }
            }
            if (UNKNOWN.equals(r.status()) && !r.skipped()) {
                unknown++;
            }
            if (GAP.equals(r.status())) {
                gaps++;
            }
        }
        return new Coverage(mustProven, mustTotal, niceProven, niceTotal, unknown, gaps);
    }
}
