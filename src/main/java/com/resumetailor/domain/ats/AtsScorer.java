package com.resumetailor.domain.ats;

import com.resumetailor.domain.matching.Keywords;
import com.resumetailor.domain.matching.SkillCatalog;
import com.resumetailor.domain.model.Requirement;
import com.resumetailor.domain.model.ResumeContent;
import com.resumetailor.domain.model.SkillGroup;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * An explainable ATS estimate (TECHNICAL_PLAN.md §12): hard skills 60, job title 20, other keywords
 * 20. Modelled on the factors scanners such as Jobscan publish. Pure functions: no AWS, Spring or AI.
 */
public final class AtsScorer {

    public static final int HARD_MAX = 60;
    public static final int TITLE_MAX = 20;
    public static final int OTHER_MAX = 20;
    private static final double ALIAS_CREDIT = 0.75;
    private static final double SKILLS_ONLY_CREDIT = 0.8;
    private static final Set<String> SENIORITY = Set.of("senior", "sr", "junior", "jr", "lead", "staff", "principal",
            "head", "chief", "intern", "associate", "trainee", "i", "ii", "iii", "iv", "v", "1", "2", "3");
    private static final Set<String> STOP = Set.of("of", "and", "the", "a", "an", "for", "in", "at", "to", "with", "&");

    private AtsScorer() {
    }

    /** What a resume says, split by where it says it. experience = bullets; skills = the skills section. */
    public record ResumeText(String summary, List<String> roleTitles, String experience, String skills) {
    }

    public record JobText(String title, List<String> keywords, List<Requirement> requirements, Integer yearsRequired) {
    }

    /** match: exact | alias | none. where: experience | summary | skills | none. */
    public record KeywordHit(String keyword, String kind, boolean must, String match, String where) {
    }

    public record Part(String key, String label, int earned, int max, String detail) {
    }

    /** years: a warning when the job asks for more years than the role dates give, else null. */
    public record AtsScore(int score, List<Part> parts, List<KeywordHit> keywords, String years, List<String> tips) {
    }

    public record Check(String key, String label, boolean ok, String detail) {
    }

    /** The text of a resume version as it prints: pass the content after the one-page fitter. */
    public static ResumeText of(ResumeContent c) {
        List<String> titles = new ArrayList<>();
        StringBuilder bullets = new StringBuilder();
        for (ResumeContent.ResumeRole r : c.roles()) {
            if (r.title() != null) {
                titles.add(r.title());
            }
            r.bullets().forEach(b -> bullets.append(b.text()).append('\n'));
        }
        StringBuilder skills = new StringBuilder();
        for (SkillGroup g : c.skillGroupsOrEmpty()) {
            skills.append(String.join(", ", g.itemsOrEmpty())).append('\n');
        }
        if (c.skillGroupsOrEmpty().isEmpty() && c.skills() != null) {
            skills.append(String.join(", ", c.skills()));
        }
        return new ResumeText(c.summary(), titles, bullets.toString(), skills.toString());
    }

    public static AtsScore score(ResumeText resume, JobText job, SkillCatalog catalog, int experienceMonths) {
        String body = nz(resume.summary()) + "\n" + nz(resume.experience());
        List<KeywordHit> hits = new ArrayList<>();
        for (String k : job.keywords()) {
            String kind = isHard(k, job.requirements(), catalog) ? "hard" : "other";
            boolean must = isMust(k, job.requirements(), catalog);
            hits.add(hit(k, kind, must, resume, body, catalog));
        }
        // A kind the job doesn't use gives its points to the other kind, so nothing is free.
        boolean anyHard = hits.stream().anyMatch(h -> "hard".equals(h.kind()));
        boolean anyOther = hits.stream().anyMatch(h -> "other".equals(h.kind()));
        int hardMax = !anyOther ? HARD_MAX + OTHER_MAX : !anyHard ? 0 : HARD_MAX;
        int otherMax = !anyHard ? HARD_MAX + OTHER_MAX : !anyOther ? 0 : OTHER_MAX;
        Title title = title(job.title(), resume);

        List<Part> parts = new ArrayList<>();
        if (hardMax > 0) {
            parts.add(new Part("hard", "Hard skills", (int) Math.round(hardMax * share(hits, "hard")), hardMax,
                    count(hits, "hard")));
        }
        parts.add(new Part("title", "Job title", title.points(), TITLE_MAX, title.detail()));
        if (otherMax > 0) {
            parts.add(new Part("other", "Other keywords", (int) Math.round(otherMax * share(hits, "other")), otherMax,
                    count(hits, "other")));
        }
        int total = parts.stream().mapToInt(Part::earned).sum();

        String years = null;
        Integer req = job.yearsRequired();
        if (req != null && req > 0 && experienceMonths < req * 12) {
            years = "The job asks for " + req + "+ years; your role dates give " + duration(experienceMonths)
                    + ". Many ATS ask this as a knockout question, and rewording can't change it.";
        }
        return new AtsScore(total, parts, hits, years, tips(hits, title));
    }

    /**
     * Pass/fail checks on the text read back from the generated PDF. pdfText may hold contact details:
     * it is only searched here, never stored or sent anywhere.
     */
    public static List<Check> searchability(String pdfText, int pages, boolean everyRoleDated) {
        String t = nz(pdfText);
        List<Check> out = new ArrayList<>();
        out.add(new Check("text", "Text can be read by a parser", t.strip().length() > 200,
                t.strip().length() > 200 ? null : "The PDF has almost no readable text."));
        boolean email = Pattern.compile("[\\w.+-]+@[\\w-]+\\.[\\w.]+").matcher(t).find();
        out.add(new Check("email", "Email address found", email, email ? null : "Add an email to your profile."));
        boolean phone = Pattern.compile("\\+?\\d[\\d\\s().-]{8,}\\d").matcher(t).find();
        out.add(new Check("phone", "Phone number found", phone, phone ? null : "Add a phone number to your profile."));
        List<String> missing = new ArrayList<>();
        for (String h : List.of("Experience", "Skills", "Education")) {
            if (!Pattern.compile("(?im)^\\s*" + h + "\\s*$").matcher(t).find()) {
                missing.add(h);
            }
        }
        out.add(new Check("headings", "Standard section headings", missing.isEmpty(),
                missing.isEmpty() ? null : "Missing: " + String.join(", ", missing) + "."));
        out.add(new Check("dates", "Every job has dates", everyRoleDated,
                everyRoleDated ? null : "Add start dates to every job on My resume."));
        out.add(new Check("pages", "One page", pages == 1, pages == 1 ? null : pages + " pages."));
        return out;
    }

    private static KeywordHit hit(String k, String kind, boolean must, ResumeText r, String body, SkillCatalog c) {
        String all = body + "\n" + nz(r.skills());
        if (!Keywords.mentions(all, k, c)) {
            return new KeywordHit(k, kind, must, "none", "none");
        }
        String match = Keywords.exact(all, k) ? "exact" : "alias";
        String where;
        if (Keywords.mentions(nz(r.experience()), k, c)) {
            where = "experience";
        } else if (Keywords.mentions(nz(r.summary()), k, c)) {
            where = "summary";
        } else {
            where = "skills";
        }
        return new KeywordHit(k, kind, must, match, where);
    }

    private static double credit(KeywordHit h) {
        if ("none".equals(h.match())) {
            return 0;
        }
        double c = "exact".equals(h.match()) ? 1 : ALIAS_CREDIT;
        return "skills".equals(h.where()) ? c * SKILLS_ONLY_CREDIT : c;
    }

    /** Weighted share of a kind's keywords the resume has; 1 when the job has none of that kind. */
    private static double share(List<KeywordHit> hits, String kind) {
        double got = 0, max = 0;
        for (KeywordHit h : hits) {
            if (!kind.equals(h.kind())) {
                continue;
            }
            double w = h.must() ? 2 : 1;
            max += w;
            got += w * credit(h);
        }
        return max == 0 ? 1 : got / max;
    }

    private static String count(List<KeywordHit> hits, String kind) {
        long all = hits.stream().filter(h -> kind.equals(h.kind())).count();
        if (all == 0) {
            return "The job lists none.";
        }
        long found = hits.stream().filter(h -> kind.equals(h.kind()) && !"none".equals(h.match())).count();
        long musts = hits.stream().filter(h -> kind.equals(h.kind()) && h.must()).count();
        long mustFound = hits.stream().filter(h -> kind.equals(h.kind()) && h.must() && !"none".equals(h.match())).count();
        return found + " of " + all + " found" + (musts > 0 ? ", " + mustFound + " of " + musts + " must-haves" : "") + ".";
    }

    /**
     * A hard skill is a tool or technology the skill catalog knows ("Kafka", "FastAPI"). Domain words,
     * methods and soft skills ("fintech", "ownership") are other keywords.
     */
    private static boolean isHard(String k, List<Requirement> reqs, SkillCatalog c) {
        String slug = c.slugOf(k);
        return slug != null && c.isKnown(slug);
    }

    private static boolean isMust(String k, List<Requirement> reqs, SkillCatalog c) {
        String slug = c.slugOf(k);
        return reqs.stream().filter(Requirement::isMust)
                .anyMatch(r -> r.skillsOrEmpty().contains(slug) || Keywords.mentions(r.text(), k, c));
    }

    private record Title(int points, String detail, String core) {
    }

    /** "Backend Engineer (Python)" → "Backend Engineer", then looked for in role titles and the summary. */
    static Title title(String jobTitle, ResumeText r) {
        String core = coreTitle(jobTitle);
        if (core.isEmpty()) {
            return new Title(TITLE_MAX, "The job has no title to match.", core);
        }
        String where = String.join("\n", r.roleTitles() == null ? List.of() : r.roleTitles()) + "\n" + nz(r.summary());
        if (Keywords.exact(where, core)) {
            return new Title(TITLE_MAX, "\"" + core + "\" is in your role titles or summary.", core);
        }
        List<String> words = Arrays.stream(core.split("\\s+"))
                .filter(w -> !STOP.contains(w.toLowerCase(Locale.ROOT))).toList();
        long found = words.stream().filter(w -> Keywords.exact(where, w)).count();
        int pts = words.isEmpty() ? 0 : (int) Math.round(12.0 * found / words.size());
        String detail = found == 0 ? "\"" + core + "\" isn't in your role titles or summary."
                : found == words.size() ? "Your role titles or summary use these words, but not the phrase \"" + core + "\"."
                : found + " of " + words.size() + " words of \"" + core + "\" are in your role titles or summary, but not the phrase.";
        return new Title(pts, detail, core);
    }

    /** The job title without seniority words or brackets: "Senior Backend Engineer (Python)" → "Backend Engineer". */
    public static String coreTitle(String title) {
        if (title == null) {
            return "";
        }
        String t = title.replaceAll("\\([^)]*\\)|\\[[^]]*]", " ");
        t = t.split("\\s[-–—|,/]\\s|,")[0];
        List<String> words = new ArrayList<>();
        for (String w : t.strip().split("\\s+")) {
            String bare = w.replaceAll("[^A-Za-z0-9+#.]", "");
            if (!bare.isEmpty() && !SENIORITY.contains(bare.toLowerCase(Locale.ROOT))) {
                words.add(bare);
            }
        }
        return String.join(" ", words);
    }

    private static List<String> tips(List<KeywordHit> hits, Title title) {
        List<String> out = new ArrayList<>();
        hits.stream().filter(h -> h.must() && "none".equals(h.match())).limit(3).forEach(h ->
                out.add("Add \"" + h.keyword() + "\" to a bullet, if you've used it: it's a must-have."));
        hits.stream().filter(h -> "alias".equals(h.match())).limit(2).forEach(h ->
                out.add("Write \"" + h.keyword() + "\" as the job spells it: some ATS (e.g. Taleo) match exact phrases only."));
        if (title.points() < TITLE_MAX && !title.core().isEmpty() && out.size() < 5) {
            out.add("Use \"" + title.core() + "\" in your summary, if it fits: recruiters often search by job title.");
        }
        hits.stream().filter(h -> !h.must() && "none".equals(h.match()) && "hard".equals(h.kind()))
                .limit(Math.max(0, 5 - out.size())).forEach(h ->
                        out.add("Add \"" + h.keyword() + "\" if you've used it."));
        return out.size() > 5 ? out.subList(0, 5) : out;
    }

    private static String duration(int months) {
        int y = months / 12, m = months % 12;
        String ys = y + (y == 1 ? " year" : " years"), ms = m + (m == 1 ? " month" : " months");
        return y == 0 ? ms : m == 0 ? ys : ys + " " + ms;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
