package com.resumetailor.domain.resume;

import com.resumetailor.domain.model.Bullet;
import com.resumetailor.domain.model.ResumeContent;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.ToIntFunction;

/**
 * Cuts content until the rendered resume is one page: drops project roles first (lowest rank
 * first), then the lowest-ranked bullets, keeping at least one bullet per job role.
 */
public final class OnePageFitter {

    public record Fit(ResumeContent content, int pages, List<Bullet> dropped, List<String> droppedRoles) {
    }

    private static final int MAX_STEPS = 60;

    private OnePageFitter() {
    }

    public static Fit fit(ResumeContent content, ToIntFunction<ResumeContent> pageCount) {
        ResumeContent current = content;
        List<Bullet> dropped = new ArrayList<>();
        List<String> droppedRoles = new ArrayList<>();
        int pages = pageCount.applyAsInt(current);
        for (int step = 0; pages > 1 && step < MAX_STEPS; step++) {
            List<ResumeContent.ResumeRole> roles = new ArrayList<>(current.roles());
            ResumeContent.ResumeRole project = roles.stream().filter(r -> "project".equals(r.kind()))
                    .min(Comparator.comparingDouble(OnePageFitter::bestRank)).orElse(null);
            if (project != null) {
                roles.remove(project);
                dropped.addAll(project.bullets());
                droppedRoles.add(project.roleId());
            } else {
                // Lowest-ranked bullet among roles that still have more than one.
                ResumeContent.ResumeRole from = null;
                Bullet lowest = null;
                for (ResumeContent.ResumeRole role : roles) {
                    if (role.bullets().size() <= 1) {
                        continue;
                    }
                    for (Bullet b : role.bullets()) {
                        if (lowest == null || b.rank() < lowest.rank()) {
                            lowest = b;
                            from = role;
                        }
                    }
                }
                if (lowest == null) {
                    break; // nothing left to cut; the caller reports the page count
                }
                Bullet cut = lowest;
                List<Bullet> kept = new ArrayList<>(from.bullets());
                kept.remove(cut);
                int idx = roles.indexOf(from);
                roles.set(idx, new ResumeContent.ResumeRole(from.roleId(), from.company(), from.title(), from.kind(),
                        from.location(), from.start(), from.end(), kept));
                dropped.add(cut);
            }
            current = new ResumeContent(current.summary(), current.summaryChecks(), roles, current.skills(),
                    current.notes(), current.skillGroups(), current.summaryAdded());
            pages = pageCount.applyAsInt(current);
        }
        return new Fit(current, pages, dropped, droppedRoles);
    }

    private static double bestRank(ResumeContent.ResumeRole role) {
        return role.bullets().stream().mapToDouble(Bullet::rank).max().orElse(0);
    }
}
