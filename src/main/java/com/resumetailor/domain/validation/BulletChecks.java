package com.resumetailor.domain.validation;

import com.resumetailor.domain.model.Bullet;
import com.resumetailor.domain.model.CheckResult;
import com.resumetailor.domain.model.Fact;
import com.resumetailor.domain.text.PiiRedactor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The code checks from TECHNICAL_PLAN.md §6. The model writes the wording; these decide what is allowed.
 * Pure functions: no AWS, Spring or AI.
 */
public final class BulletChecks {

    public static final String FACTS = "facts";
    public static final String NUMBERS = "numbers";
    public static final String SHAPE = "shape";
    public static final String OWNERSHIP = "ownership";
    public static final String PRIVACY = "privacy";

    public static final int MAX_CHARS = 220;

    private static final Set<String> OWNERSHIP_VERBS = Set.of("built", "led", "designed", "owned", "architected",
            "spearheaded", "founded", "created", "headed", "drove", "launched", "established");
    private static final Pattern OWNERSHIP_WORD = Pattern.compile(
            "(?i)\\b(built|led|designed|owned|architected|spearheaded|founded|created|headed|drove|launched|established|i\\s+(?:built|led|designed|wrote|owned|made|did))\\b");
    private static final Set<String> ACTION_VERBS = Set.of("build", "built", "led", "lead", "cut", "ran", "run", "drove", "won", "grew", "set", "shipped", "made",
            "wrote", "own", "owned", "design", "designed", "create", "created", "launch", "launched", "scaled", "reduced",
            "improved", "increased", "decreased", "developed", "implemented", "migrated", "automated", "integrated",
            "architected", "optimized", "optimised", "delivered", "mentored", "rebuilt", "refactored", "introduced",
            "replaced", "spearheaded", "established", "streamlined", "deployed", "managed", "maintained", "partnered",
            "collaborated", "added", "moved", "split", "rewrote", "halved", "doubled", "tripled", "saved", "enabled",
            "drafted", "defined", "modeled", "modelled", "authored", "engineered", "standardized", "standardised",
            "hardened", "secured", "debugged", "fixed", "resolved", "profiled", "tuned", "accelerated", "trimmed",
            "boosted", "lowered", "raised", "unified", "consolidated", "modernized", "modernised", "containerized",
            "containerised", "orchestrated", "coordinated", "piloted", "prototyped", "researched", "analyzed", "analysed",
            "measured", "instrumented", "monitored", "tested", "validated", "reviewed", "onboarded", "hired", "trained",
            "coached", "guided", "supported", "handled", "processed", "served", "powered", "published", "released",
            "upgraded", "extended", "expanded", "converted", "translated", "generated", "produced", "achieved",
            "contributed", "worked", "used", "wired", "connected", "exposed", "cached", "batched", "queued", "sharded",
            "indexed", "parallelized", "parallelised");

    private BulletChecks() {
    }

    /** All checks for one bullet in a role. factsById holds every fact of the user (any role, any state). */
    public static List<CheckResult> check(String text, List<String> factIds, String roleId, Map<String, Fact> factsById,
                                          PiiRedactor redactor) {
        List<CheckResult> results = new ArrayList<>();
        List<Fact> cited = new ArrayList<>();
        results.add(factLink(factIds, roleId, factsById, cited));
        results.add(numbers(text, cited, List.of()));
        results.add(shape(text));
        results.add(ownership(text, cited));
        results.add(privacy(text, redactor));
        return results;
    }

    static CheckResult factLink(List<String> factIds, String roleId, Map<String, Fact> factsById, List<Fact> cited) {
        if (factIds == null || factIds.isEmpty()) {
            return CheckResult.fail(FACTS, "Cites no fact. Every bullet must come from a confirmed fact.");
        }
        for (String id : factIds) {
            Fact fact = factsById.get(id);
            if (fact == null) {
                return CheckResult.fail(FACTS, "Cites a fact that does not exist.");
            }
            if (!fact.confirmed()) {
                return CheckResult.fail(FACTS, "Cites a fact you have not confirmed.");
            }
            if (roleId != null && !roleId.equals(fact.roleId())) {
                return CheckResult.fail(FACTS, "Cites a fact from a different role.");
            }
            cited.add(fact);
        }
        return CheckResult.pass(FACTS);
    }

    /** extraAllowed: numbers code itself vouches for (e.g. computed years of experience). */
    public static CheckResult numbers(String text, List<Fact> cited, List<Double> extraAllowed) {
        List<Double> allowed = new ArrayList<>(extraAllowed);
        for (Fact fact : cited) {
            allowed.addAll(Numbers.values(fact.text()));
            allowed.addAll(Numbers.values(fact.metric()));
            if (fact.story() != null) {
                allowed.addAll(Numbers.values(fact.story().scale()));
                allowed.addAll(Numbers.values(fact.story().outcome()));
            }
        }
        for (Numbers.Found found : Numbers.find(text)) {
            if (!Numbers.contains(allowed, found.value())) {
                return CheckResult.fail(NUMBERS, "Number \"" + found.raw() + "\" is not in the cited facts.");
            }
        }
        return CheckResult.pass(NUMBERS);
    }

    static CheckResult shape(String text) {
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) {
            return CheckResult.fail(SHAPE, "Empty bullet.");
        }
        if (t.length() > MAX_CHARS) {
            return CheckResult.fail(SHAPE, "Longer than 2 lines (" + t.length() + " of " + MAX_CHARS + " characters).");
        }
        String first = t.split("[\\s,]+", 2)[0].replaceAll("[^A-Za-z-]", "").toLowerCase(Locale.ROOT);
        boolean verb = ACTION_VERBS.contains(first) || (first.length() > 3 && first.endsWith("ed"));
        if (!verb) {
            return CheckResult.fail(SHAPE, "Start with an action verb (e.g. Built, Cut, Designed).");
        }
        if (t.replaceAll("(?i)\\b(e\\.g|i\\.e|etc|vs|approx)\\.", "").matches(".*[.!?]\\s+[A-Z].*")) {
            return CheckResult.fail(SHAPE, "More than one sentence. Keep one idea per bullet.");
        }
        return CheckResult.pass(SHAPE);
    }

    static CheckResult ownership(String text, List<Fact> cited) {
        var m = OWNERSHIP_WORD.matcher(text == null ? "" : text);
        if (!m.find()) {
            return CheckResult.pass(OWNERSHIP);
        }
        for (Fact fact : cited) {
            if (fact.story() != null && fact.story().ownership() != null && !fact.story().ownership().isBlank()) {
                return CheckResult.pass(OWNERSHIP);
            }
            String lower = fact.text() == null ? "" : fact.text().toLowerCase(Locale.ROOT);
            for (String v : OWNERSHIP_VERBS) {
                if (Pattern.compile("\\b" + v + "\\b").matcher(lower).find()) {
                    return CheckResult.pass(OWNERSHIP);
                }
            }
        }
        return CheckResult.fail(OWNERSHIP, "Says \"" + m.group(1) + "\", but the cited facts don't say you did it yourself. "
                + "Add who did what in the fact's work story, or use a softer verb.");
    }

    static CheckResult privacy(String text, PiiRedactor redactor) {
        List<String> leaks = redactor.leaks(text);
        return leaks.isEmpty() ? CheckResult.pass(PRIVACY)
                : CheckResult.fail(PRIVACY, "Contains " + String.join(", ", leaks) + ".");
    }

    public static boolean allPass(List<CheckResult> results) {
        return results.stream().allMatch(CheckResult::ok);
    }

    public static String failures(List<CheckResult> results) {
        return String.join(" ", results.stream().filter(r -> !r.ok()).map(CheckResult::message).toList());
    }

    public static Bullet withChecks(Bullet bullet, List<CheckResult> results, boolean needsEdit) {
        return new Bullet(bullet.id(), bullet.text(), bullet.factIds(), bullet.isDesign(), results, needsEdit,
                bullet.rank());
    }
}
