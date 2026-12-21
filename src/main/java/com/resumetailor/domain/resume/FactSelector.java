package com.resumetailor.domain.resume;

import com.resumetailor.domain.model.Fact;
import com.resumetailor.domain.model.Requirement;
import com.resumetailor.domain.model.Role;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Picks which confirmed facts become bullets, in code (TECHNICAL_PLAN.md §5): rank by must-have
 * coverage, then nice-to-have, then has a metric, then recency; up to the role's bullet limit;
 * 2–3 design slots for the most relevant roles, using facts that have a work story.
 */
public final class FactSelector {

    public static final int MAX_DESIGN = 3;

    public record Picked(Fact fact, double score, boolean design) {
    }

    public record RolePick(Role role, double relevance, List<Picked> facts) {
    }

    private FactSelector() {
    }

    public static double score(Fact fact, List<Requirement> requirements, int roleRecencyIndex) {
        Set<String> skills = new HashSet<>(fact.skillsOrEmpty());
        double must = 0, nice = 0;
        for (Requirement r : requirements) {
            boolean covers = r.factIdsOrEmpty().contains(fact.factId())
                    || r.skillsOrEmpty().stream().anyMatch(skills::contains);
            if (covers) {
                if (r.isMust()) {
                    must++;
                } else {
                    nice++;
                }
            }
        }
        double metric = (fact.metric() != null && !fact.metric().isBlank()) || !com.resumetailor.domain.validation
                .Numbers.find(fact.text()).isEmpty() ? 1 : 0;
        double recency = 1.0 / (1 + roleRecencyIndex);
        return must * 10 + nice * 3 + metric * 1.5 + recency;
    }

    /** roles: newest first. */
    public static List<RolePick> select(List<Role> roles, List<Fact> facts, List<Requirement> requirements) {
        Map<String, List<Fact>> byRole = new LinkedHashMap<>();
        for (Fact f : facts) {
            if (f.confirmed()) {
                byRole.computeIfAbsent(f.roleId(), k -> new ArrayList<>()).add(f);
            }
        }
        List<RolePick> picks = new ArrayList<>();
        for (int i = 0; i < roles.size(); i++) {
            Role role = roles.get(i);
            int index = i;
            List<Fact> roleFacts = byRole.getOrDefault(role.roleId(), List.of());
            List<Picked> ranked = new ArrayList<>(roleFacts.stream()
                    .map(f -> new Picked(f, score(f, requirements, index), false))
                    .sorted(Comparator.comparingDouble(Picked::score).reversed()).toList());
            int limit = Math.max(1, role.bulletLimit());
            List<Picked> chosen = new ArrayList<>(ranked.subList(0, Math.min(limit, ranked.size())));
            double relevance = chosen.stream().mapToDouble(Picked::score).sum();
            if (!chosen.isEmpty()) {
                picks.add(new RolePick(role, relevance, chosen));
            }
        }
        // Design slots: the most relevant roles that have a fact with a work story.
        List<RolePick> byRelevance = new ArrayList<>(picks);
        byRelevance.sort(Comparator.comparingDouble(RolePick::relevance).reversed());
        int design = 0;
        for (RolePick pick : byRelevance) {
            if (design >= MAX_DESIGN || pick.role().isProject()) {
                continue;
            }
            List<Picked> list = pick.facts();
            for (int j = 0; j < list.size(); j++) {
                if (list.get(j).fact().hasStory()) {
                    list.set(j, new Picked(list.get(j).fact(), list.get(j).score(), true));
                    design++;
                    break;
                }
            }
            if (design < MAX_DESIGN && list.stream().noneMatch(Picked::design)) {
                // Pull in a storied fact that missed the cut, replacing the lowest-ranked pick.
                Fact storied = byRole.getOrDefault(pick.role().roleId(), List.of()).stream()
                        .filter(Fact::hasStory).filter(f -> list.stream().noneMatch(p -> p.fact() == f))
                        .findFirst().orElse(null);
                if (storied != null && !list.isEmpty()) {
                    double s = list.get(list.size() - 1).score();
                    list.set(list.size() - 1, new Picked(storied, s, true));
                    design++;
                }
            }
        }
        return picks;
    }
}
