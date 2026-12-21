package com.resumetailor.service;

import com.resumetailor.domain.ats.AtsScorer;
import com.resumetailor.ai.AiSteps;
import com.resumetailor.domain.matching.Keywords;
import com.resumetailor.domain.matching.SkillCatalog;
import com.resumetailor.domain.model.AiRun;
import com.resumetailor.domain.model.Bullet;
import com.resumetailor.domain.model.CheckResult;
import com.resumetailor.domain.model.Fact;
import com.resumetailor.domain.model.Job;
import com.resumetailor.domain.model.Profile;
import com.resumetailor.domain.model.Requirement;
import com.resumetailor.domain.model.ResumeContent;
import com.resumetailor.domain.model.ResumeVersion;
import com.resumetailor.domain.model.Role;
import com.resumetailor.domain.model.SkillGroup;
import com.resumetailor.domain.resume.ExperienceCalculator;
import com.resumetailor.domain.text.PiiRedactor;
import com.resumetailor.domain.validation.BulletChecks;
import com.resumetailor.integration.FileStorage;
import com.resumetailor.pdf.PdfRenderer;
import com.resumetailor.repository.Store;
import com.resumetailor.util.Ids;
import com.resumetailor.web.error.ApiException;
import com.resumetailor.web.error.ErrorCode;
import com.resumetailor.worker.RunHandler;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Resume versions (TECHNICAL_PLAN.md §4, stages 4–5): every bullet rewritten with the job's keywords →
 * checks → one Fix round for failed bullets → draft. Edits re-run the checks; the PDF is blocked while
 * any fail.
 */
@Service
public class ResumeService implements RunHandler {

    public static final String KIND = "resume-generate";
    private static final Duration PDF_LINK_TTL = Duration.ofMinutes(5);
    private static final int MAX_BULLETS_PER_ROLE = 8;

    public record FactRef(String text, String roleId, boolean confirmed, String metric) {
    }

    public record ResumeView(String versionId, String jobId, String status, ResumeContent content, boolean passing,
                             Integer pages, List<String> dropped, boolean hasPdf, Map<String, FactRef> facts,
                             Instant createdAt, Instant updatedAt) {
    }

    public record VersionSummary(String versionId, String status, boolean passing, Integer pages, Instant createdAt) {
    }

    public record BulletPatch(String id, String text, List<String> factIds) {
    }

    public record RolePatch(String roleId, List<BulletPatch> bullets) {
    }

    /** skillGroups replaces the skills section; categories must already be on it. */
    public record PatchResume(String summary, List<String> skills, List<RolePatch> roles, List<SkillGroup> skillGroups) {
    }

    /** ats scores the content as it prints (after the one-page fitter); searchability is read back from the PDF. */
    public record Preview(String html, int pages, List<Bullet> dropped, AtsScorer.AtsScore ats,
                          List<AtsScorer.Check> searchability) {
    }

    public record PdfResult(String url, String filename, int pages, List<Bullet> dropped) {
    }

    private final Store store;
    private final ProofBankService bank;
    private final JobService jobs;
    private final RunService runs;
    private final AiSteps ai;
    private final PdfRenderer pdf;
    private final FileStorage storage;
    private final JsonMapper json;
    private final Clock clock;

    public ResumeService(Store store, ProofBankService bank, JobService jobs, RunService runs, AiSteps ai,
                         PdfRenderer pdf, FileStorage storage, JsonMapper json, Clock clock) {
        this.store = store;
        this.bank = bank;
        this.jobs = jobs;
        this.runs = runs;
        this.ai = ai;
        this.pdf = pdf;
        this.storage = storage;
        this.json = json;
        this.clock = clock;
    }

    // ---- generate

    public AiRun start(String userId, String jobId) {
        Job job = jobs.job(userId, jobId);
        if (job.requirementsOrEmpty().isEmpty() && (job.keyPhrases() == null || job.keyPhrases().isEmpty())) {
            throw new ApiException(ErrorCode.JOB_NOT_ANALYZED);
        }
        ProofBankService.Snapshot snap = bank.snapshot(userId);
        if (!snap.profile().hasIdentity()) {
            throw new ApiException(ErrorCode.PROFILE_REQUIRED);
        }
        if (snap.facts().isEmpty()) {
            throw new ApiException(ErrorCode.NO_CONFIRMED_FACTS);
        }
        if (snap.profile().skillGroupsOrEmpty().isEmpty()) {
            throw new ApiException(ErrorCode.NO_SKILL_GROUPS);
        }
        int count = store.resumes.query(ResumeVersion.keyFor(userId, jobId), false).size();
        return runs.start(userId, KIND, jobId, count, json.createObjectNode().put("jobId", jobId));
    }

    @Override
    public String kind() {
        return KIND;
    }

    /**
     * Every bullet of the resume is rewritten in place with the job's keywords: same roles, same
     * order, one new bullet per old one. Code then checks numbers, shape and privacy, marks the
     * keywords each bullet gained, and builds the skills section from the user's own categories.
     */
    @Override
    public JsonNode execute(AiRun run, Consumer<String> stage) {
        String userId = run.userId();
        Job job = jobs.job(userId, run.refId());
        ProofBankService.Snapshot snap = bank.snapshot(userId);
        if (!snap.profile().hasIdentity()) {
            throw new ApiException(ErrorCode.PROFILE_REQUIRED);
        }
        stage.accept("selecting");
        Map<String, List<Fact>> byRole = factsByRole(snap);
        if (byRole.isEmpty()) {
            throw new ApiException(ErrorCode.NO_CONFIRMED_FACTS);
        }
        PiiRedactor redactor = new PiiRedactor(snap.profile());
        SkillCatalog catalog = snap.catalog();
        int years = ExperienceCalculator.years(snap.roles(), YearMonth.now(clock.withZone(ZoneOffset.UTC)));
        List<String> keywords = keywords(job, catalog);
        Map<String, Role> rolesById = new LinkedHashMap<>();
        snap.roles().forEach(r -> rolesById.put(r.roleId(), r));
        List<SkillGroup> baseGroups = baseGroups(snap);

        List<Map<String, Object>> rolesPayload = new ArrayList<>();
        for (var e : byRole.entrySet()) {
            List<Map<String, Object>> bullets = new ArrayList<>();
            for (Fact f : e.getValue()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", f.factId());
                m.put("text", redactor.redact(f.text()));
                if (f.metric() != null) {
                    m.put("metric", redactor.redact(f.metric()));
                }
                bullets.add(m);
            }
            rolesPayload.add(Map.of("roleId", e.getKey(), "kind", rolesById.get(e.getKey()).kind(), "bullets", bullets));
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("roles", rolesPayload);
        if (snap.profile().summary() != null) {
            payload.put("summary", redactor.redact(snap.profile().summary()));
        }
        payload.put("skillGroups", baseGroups.stream()
                .map(g -> Map.of("category", g.category(), "items", g.itemsOrEmpty())).toList());
        payload.put("jobTitle", AtsScorer.coreTitle(job.title()));
        payload.put("keywords", job.keyPhrases() == null ? List.of() : job.keyPhrases());
        payload.put("mustHaves", job.requirementsOrEmpty().stream().filter(Requirement::isMust).map(Requirement::text).toList());
        payload.put("niceToHaves", job.requirementsOrEmpty().stream().filter(r -> !r.isMust()).map(Requirement::text).toList());

        stage.accept("writing");
        JsonNode out = ai.run(AiSteps.Step.REWRITE, payload);
        Map<String, String> rewritten = new HashMap<>();
        for (JsonNode b : out.path("bullets")) {
            String id = b.path("factIds").path(0).asString("");
            String text = b.path("text").asString("").strip();
            if (!text.isEmpty()) {
                rewritten.putIfAbsent(id, text);
            }
        }

        stage.accept("checking");
        Map<String, Fact> factsById = snap.factsById();
        Map<String, List<Bullet>> bulletsByRole = new LinkedHashMap<>();
        Map<String, Bullet> failed = new LinkedHashMap<>();
        Map<String, String> bulletRole = new HashMap<>();
        int n = 0;
        for (var e : byRole.entrySet()) {
            List<Bullet> list = new ArrayList<>();
            int position = 0;
            for (Fact f : e.getValue()) {
                // A bullet the model skipped keeps its original wording.
                String text = rewritten.getOrDefault(f.factId(), f.text());
                Bullet b = bullet("b" + (++n), text, f, position++, keywords, catalog);
                List<CheckResult> results = BulletChecks.check(b.text(), b.factIds(), e.getKey(), factsById, redactor);
                Bullet c = BulletChecks.withChecks(b, results, false);
                if (!BulletChecks.allPass(results)) {
                    failed.put(b.id(), c);
                    bulletRole.put(b.id(), e.getKey());
                }
                list.add(c);
            }
            bulletsByRole.put(e.getKey(), list);
        }
        if (!failed.isEmpty()) {
            stage.accept("fixing");
            List<Map<String, Object>> fix = new ArrayList<>();
            for (Bullet b : failed.values()) {
                String roleId = bulletRole.get(b.id());
                fix.add(Map.of("bulletId", b.id(), "roleId", roleId, "text", redactor.redact(b.text()),
                        "reasons", BulletChecks.failures(b.checks()),
                        "facts", byRole.get(roleId).stream().map(f -> factPayload(f, redactor)).toList()));
            }
            JsonNode fixed = ai.run(AiSteps.Step.FIX, Map.of("bullets", fix));
            Map<String, JsonNode> fixes = new HashMap<>();
            fixed.path("bullets").forEach(f -> fixes.put(f.path("bulletId").asString(), f));
            for (var e : bulletsByRole.entrySet()) {
                List<Bullet> next = new ArrayList<>();
                int position = 0;
                for (Bullet b : e.getValue()) {
                    position++;
                    if (!failed.containsKey(b.id())) {
                        next.add(b);
                        continue;
                    }
                    JsonNode f = fixes.get(b.id());
                    Bullet candidate = b;
                    if (f != null && !f.path("text").asString("").isBlank()) {
                        Fact source = factsById.get(b.factIds().get(0));
                        candidate = bullet(b.id(), f.path("text").asString().strip(), source, position - 1, keywords, catalog);
                    }
                    List<CheckResult> results = BulletChecks.check(candidate.text(), candidate.factIds(), e.getKey(),
                            factsById, redactor);
                    next.add(BulletChecks.withChecks(candidate, results, !BulletChecks.allPass(results)));
                }
                e.setValue(next);
            }
        }

        String summary = out.path("summary").asString("").strip();
        List<SkillGroup> skillGroups = withAdditions(baseGroups, out.path("skillAdditions"), job, catalog);
        List<ResumeContent.ResumeRole> roles = new ArrayList<>();
        bulletsByRole.forEach((roleId, bullets) -> roles.add(header(rolesById.get(roleId), bullets)));
        List<String> notes = new ArrayList<>();
        long needsEdit = roles.stream().flatMap(r -> r.bullets().stream()).filter(Bullet::needsEdit).count();
        if (needsEdit > 0) {
            notes.add(needsEdit + " bullet(s) still fail their checks after one retry. Edit them before downloading.");
        }
        ResumeContent content = new ResumeContent(summary, summaryChecks(summary, snap, years, redactor), roles, List.of(),
                notes, skillGroups, Keywords.added(JobService.resumeText(snap), summary, withTitle(keywords, job), catalog));
        Instant now = clock.instant();
        ResumeVersion version = new ResumeVersion(ResumeVersion.keyFor(userId, job.jobId()), Ids.ulid(), userId,
                job.jobId(), content, "draft", null, null, List.of(), now, now);
        store.resumes.put(version);
        return json.createObjectNode().put("versionId", version.versionId());
    }

    /**
     * Roles in resume order (ROLE_ORDER), each with its bullets in the order they were imported.
     * Answers saved by the old proof questions (source "answer") are left out: they were never
     * resume bullets, and one of them (a degree) once landed under a job.
     */
    static Map<String, List<Fact>> factsByRole(ProofBankService.Snapshot snap) {
        Map<String, List<Fact>> out = new LinkedHashMap<>();
        for (Role role : snap.roles()) {
            List<Fact> facts = snap.facts().stream()
                    .filter(f -> role.roleId().equals(f.roleId()) && !"answer".equals(f.source()))
                    .sorted(java.util.Comparator.comparing(Fact::createdAt, java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())))
                    .limit(MAX_BULLETS_PER_ROLE).toList();
            if (!facts.isEmpty()) {
                out.put(role.roleId(), facts);
            }
        }
        return out;
    }

    /**
     * rank decides what the one-page fitter drops first: bullets with fewer job keywords, and later
     * bullets within a role.
     */
    private static Bullet bullet(String id, String text, Fact source, int position, List<String> keywords,
                                 SkillCatalog catalog) {
        long hits = keywords.stream().filter(k -> Keywords.mentions(text, k, catalog)).count();
        List<String> added = Keywords.added(source.text(), text, keywords, catalog);
        return new Bullet(id, text, List.of(source.factId()), false, null, false, hits - position * 0.01, added);
    }

    /**
     * The job's ATS keywords, one per skill (so "REST APIs" and "RESTful APIs" are not both
     * highlighted). Older jobs without keywords fall back to the skills their requirements name.
     */
    /** The job's keywords plus its title, so a title the summary now claims is highlighted too. */
    private static List<String> withTitle(List<String> keywords, Job job) {
        String title = AtsScorer.coreTitle(job.title());
        if (title.isBlank()) {
            return keywords;
        }
        List<String> out = new ArrayList<>(keywords);
        out.add(title);
        return out;
    }

    public static List<String> keywords(Job job, SkillCatalog catalog) {
        List<String> raw = new ArrayList<>();
        if (job.keyPhrases() != null) {
            job.keyPhrases().stream().filter(k -> k != null && !k.isBlank()).map(String::strip).forEach(raw::add);
        }
        if (raw.isEmpty()) {
            // Only skills the catalog knows by name: an unknown slug ("app-inbox") is not a keyword to show.
            job.requirementsOrEmpty().forEach(r -> r.skillsOrEmpty().stream().filter(catalog::isKnown)
                    .forEach(slug -> raw.add(catalog.nameOf(slug))));
        }
        List<String> out = new ArrayList<>();
        Set<String> seen = new java.util.HashSet<>();
        for (String k : raw) {
            String slug = catalog.slugOf(k);
            if (seen.add(slug == null ? k.toLowerCase(java.util.Locale.ROOT) : slug)) {
                out.add(k);
            }
        }
        return out;
    }

    /**
     * The skills section is always the user's own, category by category. There is no fallback built
     * from detected skill tags: those included company and product names (e.g. "clevertap").
     */
    private static List<SkillGroup> baseGroups(ProofBankService.Snapshot snap) {
        return snap.profile().skillGroupsOrEmpty().stream()
                .map(g -> new SkillGroup(g.category(), g.itemsOrEmpty(), List.of())).toList();
    }

    /**
     * SkillSectionCheck: categories and their order come from the user's resume, never the model.
     * An addition must name one of the job's keywords or requirement skills and not repeat a listed
     * skill; it goes after the user's own items in its category, at most 4 per line and 10 in all.
     */
    static List<SkillGroup> withAdditions(List<SkillGroup> base, JsonNode additions, Job job, SkillCatalog catalog) {
        String jobTerms = String.join("\n", keywords(job, catalog)) + "\n"
                + job.requirementsOrEmpty().stream().flatMap(r -> r.skillsOrEmpty().stream()).map(catalog::nameOf)
                .reduce("", (a, b) -> a + "\n" + b) + "\n"
                + job.requirementsOrEmpty().stream().map(Requirement::text).reduce("", (a, b) -> a + "\n" + b);
        StringBuilder listed = new StringBuilder();
        base.forEach(g -> listed.append(String.join(", ", g.itemsOrEmpty())).append('\n'));
        Map<String, List<String>> extra = new HashMap<>();
        int total = 0;
        for (JsonNode a : additions) {
            String category = a.path("category").asString("").strip();
            SkillGroup group = base.stream().filter(g -> g.category().equalsIgnoreCase(category)).findFirst().orElse(null);
            if (group == null) {
                continue;
            }
            List<String> list = extra.computeIfAbsent(group.category(), k -> new ArrayList<>());
            for (JsonNode i : a.path("items")) {
                String item = i.asString("").strip();
                if (item.isEmpty() || item.length() > 40 || list.size() >= 4 || total >= 10
                        || !Keywords.mentions(jobTerms, item, catalog) || Keywords.mentions(listed.toString(), item, catalog)
                        || coversListed(item, listed.toString(), catalog)) {
                    continue;
                }
                list.add(item);
                listed.append(item).append('\n');
                total++;
            }
        }
        return base.stream().map(g -> {
            List<String> add = extra.getOrDefault(g.category(), List.of());
            List<String> items = new ArrayList<>(g.itemsOrEmpty());
            items.addAll(add);
            return new SkillGroup(g.category(), items, List.copyOf(add));
        }).toList();
    }

    /** "CI/CD pipelines" when "CI/CD" is already listed: a longer name for a skill already there. */
    private static boolean coversListed(String item, String listed, SkillCatalog catalog) {
        for (String line : listed.split("\n")) {
            for (String existing : line.split(",\\s*")) {
                String e = existing.strip();
                if (!e.isEmpty() && e.length() < item.length() && Keywords.mentions(item, e, catalog)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Map<String, Object> factPayload(Fact f, PiiRedactor redactor) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", f.factId());
        m.put("text", redactor.redact(f.text()));
        if (f.metric() != null) {
            m.put("metric", redactor.redact(f.metric()));
        }
        return m;
    }


    private List<CheckResult> summaryChecks(String summary, ProofBankService.Snapshot snap, int years,
                                            PiiRedactor redactor) {
        List<CheckResult> out = new ArrayList<>();
        out.add(summary.isBlank() ? CheckResult.fail(BulletChecks.SHAPE, "Write a 2-line summary.")
                : summary.length() > 300 ? CheckResult.fail(BulletChecks.SHAPE, "Longer than 2 lines.")
                : CheckResult.pass(BulletChecks.SHAPE));
        List<Fact> sources = new ArrayList<>(snap.facts());
        if (snap.profile().summary() != null) {
            // The user's own summary may state numbers too (e.g. "3+ years").
            sources.add(new Fact(snap.profile().userId(), "summary", null, snap.profile().summary(), List.of(), null,
                    "resume", true, null, null, null));
        }
        out.add(BulletChecks.numbers(summary, sources, List.of((double) years)));
        List<String> leaks = redactor.leaks(summary);
        out.add(leaks.isEmpty() ? CheckResult.pass(BulletChecks.PRIVACY)
                : CheckResult.fail(BulletChecks.PRIVACY, "Contains " + String.join(", ", leaks) + "."));
        return out;
    }

    /** HeaderFromDb: company, title, dates and location always come from the role record. */
    private static ResumeContent.ResumeRole header(Role role, List<Bullet> bullets) {
        return new ResumeContent.ResumeRole(role.roleId(), role.company(), role.title(), role.kind(), role.location(),
                role.start(), role.end(), bullets);
    }

    // ---- read and edit

    public List<VersionSummary> list(String userId, String jobId) {
        jobs.job(userId, jobId);
        return store.resumes.query(ResumeVersion.keyFor(userId, jobId), true).stream()
                .map(v -> new VersionSummary(v.versionId(), v.status(), passing(v.content()), v.pages(), v.createdAt()))
                .toList();
    }

    public ResumeVersion version(String userId, String jobId, String versionId) {
        return store.resumes.get(ResumeVersion.keyFor(userId, jobId), versionId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "Resume version"));
    }

    public ResumeView get(String userId, String jobId, String versionId) {
        ResumeVersion v = version(userId, jobId, versionId);
        return view(v, bank.snapshot(userId));
    }

    private ResumeView view(ResumeVersion v, ProofBankService.Snapshot snap) {
        // Re-check against the current resume data: a bullet whose source was deleted since breaks.
        ResumeContent content = recheck(v.content(), snap, jobs.job(v.userId(), v.jobId()));
        Map<String, FactRef> facts = new LinkedHashMap<>();
        Map<String, Fact> byId = snap.factsById();
        content.roles().forEach(r -> r.bullets().forEach(b -> b.factIdsOrEmpty().forEach(id -> {
            Fact f = byId.get(id);
            if (f != null) {
                facts.put(id, new FactRef(f.text(), f.roleId(), f.confirmed(), f.metric()));
            }
        })));
        return new ResumeView(v.versionId(), v.jobId(), v.status(), content, passing(content), v.pages(),
                v.dropped() == null ? List.of() : v.dropped(), v.pdfKey() != null, facts, v.createdAt(), v.updatedAt());
    }

    private ResumeContent recheck(ResumeContent c, ProofBankService.Snapshot snap, Job job) {
        PiiRedactor redactor = new PiiRedactor(snap.profile());
        Map<String, Fact> byId = snap.factsById();
        Map<String, Role> roles = new HashMap<>();
        snap.roles().forEach(r -> roles.put(r.roleId(), r));
        List<String> keywords = keywords(job, snap.catalog());
        List<ResumeContent.ResumeRole> out = new ArrayList<>();
        for (ResumeContent.ResumeRole r : c.roles()) {
            List<Bullet> bullets = r.bullets().stream().map(b -> {
                Fact source = b.factIdsOrEmpty().isEmpty() ? null : byId.get(b.factIds().get(0));
                List<String> added = source == null ? b.addedOrEmpty()
                        : Keywords.added(source.text(), b.text(), keywords, snap.catalog());
                Bullet withAdded = new Bullet(b.id(), b.text(), b.factIds(), b.isDesign(), null, false, b.rank(), added);
                List<CheckResult> results = BulletChecks.check(b.text(), b.factIds(), r.roleId(), byId, redactor);
                return BulletChecks.withChecks(withAdded, results, !BulletChecks.allPass(results));
            }).toList();
            Role role = roles.get(r.roleId());
            out.add(role != null ? header(role, bullets) : new ResumeContent.ResumeRole(r.roleId(), r.company(), r.title(),
                    r.kind(), r.location(), r.start(), r.end(), bullets));
        }
        int years = ExperienceCalculator.years(snap.roles(), YearMonth.now(clock.withZone(ZoneOffset.UTC)));
        Set<String> proven = snap.proven();
        List<String> skills = c.skills() == null ? List.of() : c.skills().stream()
                .filter(s -> proven.contains(snap.catalog().slugOf(s))).toList();
        String summary = c.summary() == null ? "" : c.summary();
        return new ResumeContent(c.summary(), summaryChecks(summary, snap, years, redactor), out, skills, c.notes(),
                markAdded(c.skillGroupsOrEmpty(), snap.profile().skillGroupsOrEmpty()),
                Keywords.added(JobService.resumeText(snap), summary, withTitle(keywords, job), snap.catalog()));
    }

    /** added = items that are not on the same line of the user's own skills section. */
    static List<SkillGroup> markAdded(List<SkillGroup> groups, List<SkillGroup> own) {
        if (own.isEmpty()) {
            return groups;
        }
        return groups.stream().map(g -> {
            Set<String> mine = new java.util.HashSet<>();
            own.stream().filter(o -> o.category().equalsIgnoreCase(g.category()))
                    .forEach(o -> o.itemsOrEmpty().forEach(i -> mine.add(i.strip().toLowerCase(java.util.Locale.ROOT))));
            List<String> added = g.itemsOrEmpty().stream()
                    .filter(i -> !mine.contains(i.strip().toLowerCase(java.util.Locale.ROOT))).toList();
            return new SkillGroup(g.category(), g.itemsOrEmpty(), added);
        }).toList();
    }

    public static boolean passing(ResumeContent c) {
        boolean bullets = c.roles().stream().flatMap(r -> r.bullets().stream()).allMatch(Bullet::passes);
        boolean summary = c.summaryChecks() == null || c.summaryChecks().stream().allMatch(CheckResult::ok);
        return bullets && summary;
    }

    public ResumeView patch(String userId, String jobId, String versionId, PatchResume in) {
        ResumeVersion v = version(userId, jobId, versionId);
        ProofBankService.Snapshot snap = bank.snapshot(userId);
        ResumeContent c = v.content();
        List<ResumeContent.ResumeRole> roles = c.roles();
        List<String> notes = new ArrayList<>();
        if (in.roles() != null) {
            Map<String, ResumeContent.ResumeRole> old = new LinkedHashMap<>();
            c.roles().forEach(r -> old.put(r.roleId(), r));
            Map<String, Role> dbRoles = new HashMap<>();
            snap.roles().forEach(r -> dbRoles.put(r.roleId(), r));
            roles = new ArrayList<>();
            int n = c.roles().stream().mapToInt(r -> r.bullets().size()).sum() + 1;
            for (RolePatch rp : in.roles()) {
                ResumeContent.ResumeRole prev = old.get(rp.roleId());
                Role db = dbRoles.get(rp.roleId());
                if (prev == null && db == null) {
                    throw new ApiException(ErrorCode.NOT_FOUND, "Role");
                }
                Map<String, Bullet> prevBullets = new HashMap<>();
                if (prev != null) {
                    prev.bullets().forEach(b -> prevBullets.put(b.id(), b));
                }
                double minRank = prevBullets.values().stream().mapToDouble(Bullet::rank).min().orElse(0);
                List<Bullet> bullets = new ArrayList<>();
                for (BulletPatch bp : rp.bullets() == null ? List.<BulletPatch>of() : rp.bullets()) {
                    if (bp.text() == null || bp.text().isBlank()) {
                        continue;
                    }
                    Bullet p = bp.id() == null ? null : prevBullets.get(bp.id());
                    bullets.add(new Bullet(p != null ? p.id() : "b" + (n++) + Ids.randomToken(2), bp.text().strip(),
                            bp.factIds() != null ? bp.factIds() : p != null ? p.factIds() : List.of(),
                            p != null && p.isDesign(), null, false, p != null ? p.rank() : minRank - 0.1, null));
                }
                if (!bullets.isEmpty()) {
                    roles.add(db != null ? header(db, bullets) : new ResumeContent.ResumeRole(prev.roleId(), prev.company(),
                            prev.title(), prev.kind(), prev.location(), prev.start(), prev.end(), bullets));
                }
            }
        }
        List<String> skills = c.skills();
        if (in.skills() != null) {
            Set<String> proven = snap.proven();
            List<String> kept = new ArrayList<>();
            for (String s : in.skills()) {
                String slug = snap.catalog().slugOf(s);
                if (slug != null && proven.contains(slug)) {
                    kept.add(s.strip());
                } else if (s != null && !s.isBlank()) {
                    notes.add("Removed \"" + s.strip() + "\" from skills: nothing in your resume shows it.");
                }
            }
            skills = kept.stream().distinct().limit(20).toList();
        }
        List<SkillGroup> groups = c.skillGroupsOrEmpty();
        if (in.skillGroups() != null) {
            Set<String> allowed = new java.util.HashSet<>();
            c.skillGroupsOrEmpty().forEach(g -> allowed.add(g.category().toLowerCase(java.util.Locale.ROOT)));
            snap.profile().skillGroupsOrEmpty().forEach(g -> allowed.add(g.category().toLowerCase(java.util.Locale.ROOT)));
            groups = ProofBankService.cleanGroups(in.skillGroups()).stream()
                    .filter(g -> allowed.contains(g.category().toLowerCase(java.util.Locale.ROOT))).toList();
        }
        ResumeContent next = recheck(new ResumeContent(in.summary() != null ? in.summary().strip() : c.summary(),
                c.summaryChecks(), roles, skills, notes, groups, List.of()), snap, jobs.job(userId, jobId));
        ResumeVersion updated = new ResumeVersion(v.jobKey(), v.versionId(), userId, jobId, next, "draft", v.pdfKey(),
                v.pages(), v.dropped(), v.createdAt(), clock.instant());
        store.resumes.put(updated);
        return view(updated, snap);
    }

    // ---- preview and PDF

    public Preview preview(String userId, String jobId, String versionId) {
        ResumeVersion v = version(userId, jobId, versionId);
        ProofBankService.Snapshot snap = bank.snapshot(userId);
        PdfRenderer.Rendered r = pdf.renderFitted(snap.profile(), v.content());
        ResumeContent printed = r.fit().content();
        Job job = jobs.job(userId, jobId);
        int months = ExperienceCalculator.months(snap.roles(), YearMonth.now(clock.withZone(ZoneOffset.UTC)));
        AtsScorer.AtsScore ats = AtsScorer.score(AtsScorer.of(printed), JobService.jobText(job, snap.catalog()),
                snap.catalog(), months);
        // Jobs need dates; projects often have none.
        boolean dated = printed.roles().stream().filter(x -> !"project".equals(x.kind()))
                .allMatch(x -> x.start() != null && !x.start().isBlank());
        List<AtsScorer.Check> checks = AtsScorer.searchability(PdfRenderer.text(r.pdf()), r.fit().pages(), dated);
        return new Preview(r.html(), r.fit().pages(), r.fit().dropped(), ats, checks);
    }

    public PdfResult export(String userId, String jobId, String versionId) {
        ResumeVersion v = version(userId, jobId, versionId);
        ProofBankService.Snapshot snap = bank.snapshot(userId);
        ResumeContent content = recheck(v.content(), snap, jobs.job(userId, jobId));
        if (!passing(content)) {
            throw new ApiException(ErrorCode.CHECKS_FAILING);
        }
        PdfRenderer.Rendered r = pdf.renderFitted(snap.profile(), content);
        String key = "pdf/" + userId + "/" + jobId + "/" + versionId + ".pdf";
        storage.write(key, r.pdf(), "application/pdf");
        List<String> dropped = r.fit().dropped().stream().map(Bullet::id).toList();
        store.resumes.put(new ResumeVersion(v.jobKey(), versionId, userId, jobId, content, "exported", key,
                r.fit().pages(), dropped, v.createdAt(), clock.instant()));
        String filename = filename(snap.profile(), jobs.job(userId, jobId));
        return new PdfResult(storage.downloadUrl(key, filename, PDF_LINK_TTL), filename, r.fit().pages(), r.fit().dropped());
    }

    public PdfResult pdfLink(String userId, String jobId, String versionId) {
        ResumeVersion v = version(userId, jobId, versionId);
        if (v.pdfKey() == null) {
            throw new ApiException(ErrorCode.NOT_FOUND, "No PDF", "Make the PDF first.");
        }
        String filename = filename(bank.profile(userId), jobs.job(userId, jobId));
        return new PdfResult(storage.downloadUrl(v.pdfKey(), filename, PDF_LINK_TTL), filename,
                v.pages() == null ? 1 : v.pages(), List.of());
    }

    static String filename(Profile p, Job job) {
        String base = (p.name() == null ? "Resume" : p.name()) + (job.company() == null ? "" : " - " + job.company());
        return base.replaceAll("[^A-Za-z0-9 ._-]", "").replaceAll("\\s+", " ").strip() + ".pdf";
    }
}
