package com.resumetailor.service;

import com.resumetailor.ai.AiSteps;
import com.resumetailor.domain.matching.MatchEngine;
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
import com.resumetailor.domain.model.WorkStory;
import com.resumetailor.domain.resume.ExperienceCalculator;
import com.resumetailor.domain.resume.FactSelector;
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
 * Resume versions (TECHNICAL_PLAN.md §4, stages 4–5): select facts in code → Rewrite → checks →
 * one Fix round for failed bullets → draft. Edits re-run the checks; the PDF is blocked while any fail.
 */
@Service
public class ResumeService implements RunHandler {

    public static final String KIND = "resume-generate";
    private static final Duration PDF_LINK_TTL = Duration.ofMinutes(5);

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

    public record PatchResume(String summary, List<String> skills, List<RolePatch> roles) {
    }

    public record Preview(String html, int pages, List<Bullet> dropped) {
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
        if (job.requirementsOrEmpty().isEmpty()) {
            throw new ApiException(ErrorCode.JOB_NOT_ANALYZED);
        }
        ProofBankService.Snapshot snap = bank.snapshot(userId);
        if (!snap.profile().hasIdentity()) {
            throw new ApiException(ErrorCode.PROFILE_REQUIRED);
        }
        if (snap.confirmedFacts().isEmpty()) {
            throw new ApiException(ErrorCode.NO_CONFIRMED_FACTS);
        }
        int count = store.resumes.query(ResumeVersion.keyFor(userId, jobId), false).size();
        return runs.start(userId, KIND, jobId, count, json.createObjectNode().put("jobId", jobId));
    }

    @Override
    public String kind() {
        return KIND;
    }

    @Override
    public JsonNode execute(AiRun run, Consumer<String> stage) {
        String userId = run.userId();
        Job job = jobs.job(userId, run.refId());
        ProofBankService.Snapshot snap = bank.snapshot(userId);
        if (!snap.profile().hasIdentity()) {
            throw new ApiException(ErrorCode.PROFILE_REQUIRED);
        }
        stage.accept("selecting");
        List<Requirement> reqs = MatchEngine.applyAll(job.requirementsOrEmpty(), snap.facts(), snap.notUsed());
        List<FactSelector.RolePick> picks = FactSelector.select(snap.roles(), snap.facts(), reqs);
        if (picks.isEmpty()) {
            throw new ApiException(ErrorCode.NO_CONFIRMED_FACTS);
        }
        PiiRedactor redactor = new PiiRedactor(snap.profile());
        SkillCatalog catalog = snap.catalog();
        int years = ExperienceCalculator.years(snap.roles(), YearMonth.now(clock.withZone(ZoneOffset.UTC)));
        List<String> proven = provenSkillsByRelevance(snap, reqs);
        Map<String, Double> scores = new HashMap<>();
        Map<String, Role> rolesById = new LinkedHashMap<>();
        snap.roles().forEach(r -> rolesById.put(r.roleId(), r));

        List<Map<String, Object>> rolesPayload = new ArrayList<>();
        for (FactSelector.RolePick pick : picks) {
            List<Map<String, Object>> facts = new ArrayList<>();
            for (FactSelector.Picked p : pick.facts()) {
                scores.put(p.fact().factId(), p.score());
                Map<String, Object> f = new LinkedHashMap<>();
                f.put("id", p.fact().factId());
                f.put("text", redactor.redact(p.fact().text()));
                if (p.fact().metric() != null) {
                    f.put("metric", redactor.redact(p.fact().metric()));
                }
                f.put("design", p.design());
                if (p.design() && p.fact().story() != null) {
                    f.put("story", redactStory(p.fact().story(), redactor));
                }
                facts.add(f);
            }
            rolesPayload.add(Map.of("roleId", pick.role().roleId(), "kind", pick.role().kind(),
                    "slots", pick.facts().size(), "facts", facts));
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("roles", rolesPayload);
        payload.put("mustHaves", reqs.stream().filter(Requirement::isMust).map(Requirement::text).toList());
        payload.put("keyPhrases", job.keyPhrases() == null ? List.of() : job.keyPhrases());
        payload.put("yearsOfExperience", years);
        payload.put("provenSkills", proven.stream().map(catalog::nameOf).toList());

        stage.accept("writing");
        JsonNode out = ai.run(AiSteps.Step.REWRITE, payload);
        Map<String, Fact> factsById = snap.factsById();
        Map<String, List<Bullet>> byRole = new LinkedHashMap<>();
        picks.forEach(p -> byRole.put(p.role().roleId(), new ArrayList<>()));
        int n = 0;
        for (JsonNode b : out.path("bullets")) {
            String roleId = b.path("roleId").asString("");
            if (!byRole.containsKey(roleId)) {
                continue;
            }
            List<String> ids = new ArrayList<>();
            b.path("factIds").forEach(id -> ids.add(id.asString()));
            double rank = ids.stream().mapToDouble(id -> scores.getOrDefault(id, 0d)).max().orElse(0);
            byRole.get(roleId).add(new Bullet("b" + (++n), b.path("text").asString("").strip(), ids,
                    b.path("isDesign").asBoolean(false), null, false, rank));
        }

        stage.accept("checking");
        Map<String, Bullet> failed = new LinkedHashMap<>();
        Map<String, String> bulletRole = new HashMap<>();
        for (var e : byRole.entrySet()) {
            List<Bullet> checked = new ArrayList<>();
            for (Bullet b : e.getValue()) {
                List<CheckResult> results = BulletChecks.check(b.text(), b.factIds(), e.getKey(), factsById, redactor);
                Bullet c = BulletChecks.withChecks(b, results, false);
                if (!BulletChecks.allPass(results)) {
                    failed.put(b.id(), c);
                    bulletRole.put(b.id(), e.getKey());
                }
                checked.add(c);
            }
            e.setValue(checked);
        }
        if (!failed.isEmpty()) {
            stage.accept("fixing");
            List<Map<String, Object>> fix = new ArrayList<>();
            for (Bullet b : failed.values()) {
                String roleId = bulletRole.get(b.id());
                fix.add(Map.of("bulletId", b.id(), "roleId", roleId, "text", redactor.redact(b.text()),
                        "reasons", BulletChecks.failures(b.checks()),
                        "facts", snap.confirmedFacts().stream().filter(f -> roleId.equals(f.roleId())).limit(12)
                                .map(f -> factPayload(f, redactor)).toList()));
            }
            JsonNode fixed = ai.run(AiSteps.Step.FIX, Map.of("bullets", fix));
            Map<String, JsonNode> fixes = new HashMap<>();
            fixed.path("bullets").forEach(f -> fixes.put(f.path("bulletId").asString(), f));
            for (var e : byRole.entrySet()) {
                List<Bullet> next = new ArrayList<>();
                for (Bullet b : e.getValue()) {
                    JsonNode f = fixes.get(b.id());
                    if (!failed.containsKey(b.id())) {
                        next.add(b);
                        continue;
                    }
                    Bullet candidate = b;
                    if (f != null) {
                        List<String> ids = new ArrayList<>();
                        f.path("factIds").forEach(id -> ids.add(id.asString()));
                        candidate = new Bullet(b.id(), f.path("text").asString(b.text()).strip(), ids, b.isDesign(), null,
                                false, b.rank());
                    }
                    List<CheckResult> results = BulletChecks.check(candidate.text(), candidate.factIds(), e.getKey(),
                            factsById, redactor);
                    next.add(BulletChecks.withChecks(candidate, results, !BulletChecks.allPass(results)));
                }
                e.setValue(next);
            }
        }

        String summary = out.path("summary").asString("").strip();
        List<String> skills = sectionSkills(out.path("skills"), catalog, snap.proven(), proven);
        List<ResumeContent.ResumeRole> roles = new ArrayList<>();
        for (FactSelector.RolePick pick : picks) {
            List<Bullet> bullets = byRole.get(pick.role().roleId());
            if (bullets.isEmpty()) {
                continue;
            }
            roles.add(header(pick.role(), bullets));
        }
        List<String> notes = new ArrayList<>();
        long needsEdit = roles.stream().flatMap(r -> r.bullets().stream()).filter(Bullet::needsEdit).count();
        if (needsEdit > 0) {
            notes.add(needsEdit + " bullet(s) still fail their checks after one retry. Edit them before downloading.");
        }
        ResumeContent content = new ResumeContent(summary, summaryChecks(summary, snap, years, redactor), roles, skills, notes);
        Instant now = clock.instant();
        ResumeVersion version = new ResumeVersion(ResumeVersion.keyFor(userId, job.jobId()), Ids.ulid(), userId,
                job.jobId(), content, "draft", null, null, List.of(), now, now);
        store.resumes.put(version);
        return json.createObjectNode().put("versionId", version.versionId());
    }

    private static Map<String, Object> factPayload(Fact f, PiiRedactor redactor) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", f.factId());
        m.put("text", redactor.redact(f.text()));
        if (f.metric() != null) {
            m.put("metric", redactor.redact(f.metric()));
        }
        if (f.story() != null) {
            m.put("story", redactStory(f.story(), redactor));
        }
        return m;
    }

    private static WorkStory redactStory(WorkStory s, PiiRedactor r) {
        return new WorkStory(r.redact(s.problem()), r.redact(s.parts()), r.redact(s.why()), r.redact(s.scale()),
                r.redact(s.failures()), r.redact(s.ownership()), r.redact(s.outcome()));
    }

    /** Proven skills, those the JD asks for first. */
    private static List<String> provenSkillsByRelevance(ProofBankService.Snapshot snap, List<Requirement> reqs) {
        Set<String> proven = snap.proven();
        Set<String> ordered = new LinkedHashSet<>();
        reqs.stream().filter(Requirement::isMust).forEach(r -> r.skillsOrEmpty().stream().filter(proven::contains).forEach(ordered::add));
        reqs.stream().filter(r -> !r.isMust()).forEach(r -> r.skillsOrEmpty().stream().filter(proven::contains).forEach(ordered::add));
        ordered.addAll(new java.util.TreeSet<>(proven));
        return new ArrayList<>(ordered);
    }

    /** SkillSectionCheck: only proven skills reach the resume, whatever the model returned. */
    private static List<String> sectionSkills(JsonNode names, SkillCatalog catalog, Set<String> proven, List<String> fallback) {
        Set<String> slugs = new LinkedHashSet<>();
        names.forEach(n -> {
            String slug = catalog.slugOf(n.asString(""));
            if (slug != null && proven.contains(slug)) {
                slugs.add(slug);
            }
        });
        if (slugs.size() < 4) {
            fallback.stream().limit(14).forEach(slugs::add);
        }
        return slugs.stream().limit(16).map(catalog::nameOf).toList();
    }

    private static List<CheckResult> summaryChecks(String summary, ProofBankService.Snapshot snap, int years,
                                                   PiiRedactor redactor) {
        List<CheckResult> out = new ArrayList<>();
        out.add(summary.isBlank() ? CheckResult.fail(BulletChecks.SHAPE, "Write a 2-line summary.")
                : summary.length() > 300 ? CheckResult.fail(BulletChecks.SHAPE, "Longer than 2 lines.")
                : CheckResult.pass(BulletChecks.SHAPE));
        out.add(BulletChecks.numbers(summary, snap.confirmedFacts(), List.of((double) years)));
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
        // Re-check against the current proof bank: a fact deleted or unconfirmed since breaks its bullets.
        ResumeContent content = recheck(v.content(), snap);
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

    private ResumeContent recheck(ResumeContent c, ProofBankService.Snapshot snap) {
        PiiRedactor redactor = new PiiRedactor(snap.profile());
        Map<String, Fact> byId = snap.factsById();
        Map<String, Role> roles = new HashMap<>();
        snap.roles().forEach(r -> roles.put(r.roleId(), r));
        List<ResumeContent.ResumeRole> out = new ArrayList<>();
        for (ResumeContent.ResumeRole r : c.roles()) {
            List<Bullet> bullets = r.bullets().stream().map(b -> {
                List<CheckResult> results = BulletChecks.check(b.text(), b.factIds(), r.roleId(), byId, redactor);
                return BulletChecks.withChecks(b, results, !BulletChecks.allPass(results));
            }).toList();
            Role role = roles.get(r.roleId());
            out.add(role != null ? header(role, bullets) : new ResumeContent.ResumeRole(r.roleId(), r.company(), r.title(),
                    r.kind(), r.location(), r.start(), r.end(), bullets));
        }
        int years = ExperienceCalculator.years(snap.roles(), YearMonth.now(clock.withZone(ZoneOffset.UTC)));
        Set<String> proven = snap.proven();
        List<String> skills = c.skills() == null ? List.of() : c.skills().stream()
                .filter(s -> proven.contains(snap.catalog().slugOf(s))).toList();
        return new ResumeContent(c.summary(), summaryChecks(c.summary() == null ? "" : c.summary(), snap, years, redactor),
                out, skills, c.notes());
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
                            p != null && p.isDesign(), null, false, p != null ? p.rank() : minRank - 0.1));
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
                    notes.add("Removed \"" + s.strip() + "\" from skills: no confirmed fact proves it.");
                }
            }
            skills = kept.stream().distinct().limit(20).toList();
        }
        ResumeContent next = recheck(new ResumeContent(in.summary() != null ? in.summary().strip() : c.summary(),
                c.summaryChecks(), roles, skills, notes), snap);
        ResumeVersion updated = new ResumeVersion(v.jobKey(), v.versionId(), userId, jobId, next, "draft", v.pdfKey(),
                v.pages(), v.dropped(), v.createdAt(), clock.instant());
        store.resumes.put(updated);
        return view(updated, snap);
    }

    // ---- preview and PDF

    public Preview preview(String userId, String jobId, String versionId) {
        ResumeVersion v = version(userId, jobId, versionId);
        Profile profile = bank.profile(userId);
        PdfRenderer.Rendered r = pdf.renderFitted(profile, v.content());
        return new Preview(r.html(), r.fit().pages(), r.fit().dropped());
    }

    public PdfResult export(String userId, String jobId, String versionId) {
        ResumeVersion v = version(userId, jobId, versionId);
        ProofBankService.Snapshot snap = bank.snapshot(userId);
        ResumeContent content = recheck(v.content(), snap);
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
