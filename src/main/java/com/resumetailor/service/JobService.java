package com.resumetailor.service;

import com.resumetailor.domain.matching.MatchEngine;
import com.resumetailor.domain.matching.SkillCatalog;
import com.resumetailor.domain.model.AiRun;
import com.resumetailor.domain.model.Fact;
import com.resumetailor.domain.model.Job;
import com.resumetailor.domain.model.Requirement;
import com.resumetailor.domain.model.Skill;
import com.resumetailor.domain.model.WorkStory;
import com.resumetailor.domain.resume.ExperienceCalculator;
import com.resumetailor.integration.JobPageFetcher;
import com.resumetailor.repository.Store;
import com.resumetailor.util.Ids;
import com.resumetailor.web.error.ApiException;
import com.resumetailor.web.error.ErrorCode;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Jobs, matching and proof answers (TECHNICAL_PLAN.md §4, stages 2–3). */
@Service
public class JobService {

    public static final String KIND = "job-analyze";
    private static final int MAX_TEXT = 30_000;

    public record CreateJob(String source, String text, String s3Key, String url) {
    }

    public record RequirementEdit(String id, String text, String priority, List<String> skills) {
    }

    public record PatchJob(String title, String company, String rawText, List<RequirementEdit> requirements) {
    }

    public record Answer(String requirementId, String roleId, String text, String metric, WorkStory story) {
    }

    public record Answers(List<Answer> answers, List<String> notUsed, List<String> skip, List<String> unskip) {
    }

    public record JobView(String jobId, String source, String url, String title, String company, String status,
                          String error, long revision, String rawText, boolean hasImage, List<Requirement> requirements,
                          List<String> keyPhrases, Integer yearsRequired, int experienceMonths,
                          MatchEngine.Coverage coverage, String lastRunId, Instant createdAt, Instant updatedAt) {
    }

    public record JobSummary(String jobId, String source, String title, String company, String status,
                             MatchEngine.Coverage coverage, Instant createdAt, Instant updatedAt) {
    }

    private final Store store;
    private final ProofBankService bank;
    private final UploadService uploads;
    private final RunService runs;
    private final JsonMapper json;
    private final Clock clock;

    public JobService(Store store, ProofBankService bank, UploadService uploads, RunService runs, JsonMapper json,
                      Clock clock) {
        this.store = store;
        this.bank = bank;
        this.uploads = uploads;
        this.runs = runs;
        this.json = json;
        this.clock = clock;
    }

    public JobView create(String userId, CreateJob in) {
        String source = in.source() == null ? "text" : in.source();
        String text = null, s3Key = null, url = null;
        switch (source) {
            case "text" -> {
                text = in.text() == null ? "" : in.text().strip();
                if (text.length() < 40) {
                    throw new ApiException(ErrorCode.INVALID_REQUEST, "JD too short", "Paste the full job description.");
                }
                if (text.length() > MAX_TEXT) {
                    text = text.substring(0, MAX_TEXT);
                }
            }
            case "image" -> {
                uploads.requireOwned(userId, in.s3Key());
                s3Key = in.s3Key();
            }
            case "link" -> url = JobPageFetcher.validate(in.url()).toString();
            default -> throw new ApiException(ErrorCode.INVALID_REQUEST, "Bad source", "Use text, image or link.");
        }
        Instant now = clock.instant();
        Job job = new Job(userId, Ids.ulid(), source, text, s3Key, url, null, null, List.of(), List.of(), null, "new",
                1, 1, null, null, now, now);
        store.jobs.put(job);
        return view(job, bank.snapshot(userId));
    }

    public List<JobSummary> list(String userId) {
        ProofBankService.Snapshot snap = bank.snapshot(userId);
        return store.jobs.query(userId, true).stream().map(j -> {
            List<Requirement> reqs = MatchEngine.applyAll(j.requirementsOrEmpty(), snap.facts(), snap.notUsed());
            return new JobSummary(j.jobId(), j.source(), j.title(), j.company(), j.status(), MatchEngine.coverage(reqs),
                    j.createdAt(), j.updatedAt());
        }).toList();
    }

    public Job job(String userId, String jobId) {
        return store.jobs.get(userId, jobId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "Job"));
    }

    public JobView get(String userId, String jobId) {
        return view(job(userId, jobId), bank.snapshot(userId));
    }

    /** Requirements are re-matched on every read, so a changed proof bank shows immediately. */
    public JobView view(Job job, ProofBankService.Snapshot snap) {
        List<Requirement> reqs = MatchEngine.applyAll(job.requirementsOrEmpty(), snap.facts(), snap.notUsed());
        int months = ExperienceCalculator.months(snap.roles(), YearMonth.now(clock.withZone(ZoneOffset.UTC)));
        String status = job.status();
        if (("questions".equals(status) || "ready".equals(status)) && !reqs.isEmpty()) {
            status = MatchEngine.coverage(reqs).unknown() > 0 ? "questions" : "ready";
        }
        return new JobView(job.jobId(), job.source(), job.url(), job.title(), job.company(), status, job.error(),
                job.revision(), job.rawText(), job.s3Key() != null, reqs, job.keyPhrases(), job.yearsRequired(), months,
                MatchEngine.coverage(reqs), job.lastRunId(), job.createdAt(), job.updatedAt());
    }

    public JobView patch(String userId, String jobId, PatchJob in) {
        Job j = job(userId, jobId);
        Instant now = clock.instant();
        Job updated;
        if (in.rawText() != null) {
            String text = in.rawText().strip();
            if (text.length() < 40) {
                throw new ApiException(ErrorCode.INVALID_REQUEST, "JD too short", "Paste the full job description.");
            }
            // New input: start over with a new revision, so a running analysis for the old text is ignored.
            updated = new Job(userId, jobId, "link".equals(j.source()) ? "link" : "text",
                    text.length() > MAX_TEXT ? text.substring(0, MAX_TEXT) : text, "image".equals(j.source()) ? null : j.s3Key(),
                    j.url(), in.title() != null ? in.title() : j.title(), in.company() != null ? in.company() : j.company(),
                    List.of(), List.of(), null, "new", j.revision() + 1, j.version() + 1, j.lastRunId(), null, j.createdAt(), now);
            if ("image".equals(j.source())) {
                updated = new Job(userId, jobId, "text", updated.rawText(), null, null, updated.title(), updated.company(),
                        List.of(), List.of(), null, "new", updated.revision(), updated.version(), j.lastRunId(), null,
                        j.createdAt(), now);
            }
        } else {
            List<Requirement> reqs = j.requirementsOrEmpty();
            if (in.requirements() != null) {
                SkillCatalog catalog = bank.snapshot(userId).catalog();
                Map<String, Requirement> old = new java.util.HashMap<>();
                reqs.forEach(r -> old.put(r.id(), r));
                List<Requirement> next = new ArrayList<>();
                int n = reqs.size();
                for (RequirementEdit e : in.requirements()) {
                    if (e.text() == null || e.text().isBlank()) {
                        continue;
                    }
                    Requirement prev = e.id() == null ? null : old.get(e.id());
                    List<String> skills = e.skills() != null ? catalog.normalize(e.skills())
                            : prev != null ? prev.skills() : catalog.scan(e.text());
                    String priority = "nice".equals(e.priority()) ? "nice" : "must";
                    next.add(prev != null
                            ? new Requirement(prev.id(), e.text().strip(), priority, skills, prev.status(), prev.factIds(),
                            prev.questions(), prev.suggestedRoleId(), prev.skipped(), prev.matchedBy())
                            : new Requirement("r" + (++n) + "_" + Ids.randomToken(3), e.text().strip(), priority, skills,
                            MatchEngine.UNKNOWN, List.of(), List.of(), null, false, null));
                }
                reqs = next;
            }
            updated = new Job(userId, jobId, j.source(), j.rawText(), j.s3Key(), j.url(),
                    in.title() != null ? in.title().strip() : j.title(),
                    in.company() != null ? in.company().strip() : j.company(), reqs, j.keyPhrases(), j.yearsRequired(),
                    j.status(), j.revision(), j.version() + 1, j.lastRunId(), j.error(), j.createdAt(), now);
        }
        if (!store.jobs.put(updated, Store.jobVersion(j.version()))) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
        return view(updated, bank.snapshot(userId));
    }

    public void delete(String userId, String jobId) {
        job(userId, jobId);
        String jobKey = com.resumetailor.domain.model.ResumeVersion.keyFor(userId, jobId);
        store.resumes.query(jobKey, false).forEach(v -> store.resumes.delete(jobKey, v.versionId()));
        store.jobs.delete(userId, jobId);
    }

    /** Starts analysis, or returns the run already working on this revision. force re-runs a finished one. */
    public AiRun analyze(String userId, String jobId, boolean force) {
        Job j = job(userId, jobId);
        if (j.lastRunId() != null) {
            AiRun last = store.runs.get(userId, j.lastRunId()).map(r -> runs.get(userId, r.runId())).orElse(null);
            if (last != null && last.isActive()) {
                return last;
            }
        }
        long revision = force && !"new".equals(j.status()) ? j.revision() + 1 : j.revision();
        AiRun run = runs.start(userId, KIND, jobId, revision, json.createObjectNode().put("jobId", jobId));
        if (run.isActive()) {
            Job updated = new Job(userId, jobId, j.source(), j.rawText(), j.s3Key(), j.url(), j.title(), j.company(),
                    j.requirements(), j.keyPhrases(), j.yearsRequired(), "analyzing", revision, j.version() + 1,
                    run.runId(), null, j.createdAt(), clock.instant());
            if (!store.jobs.put(updated, Store.jobVersion(j.version()))) {
                // Someone else started it at the same moment: report theirs.
                Job now = job(userId, jobId);
                return now.lastRunId() == null ? run : runs.get(userId, now.lastRunId());
            }
        }
        return run;
    }

    /** Saves answers as confirmed facts, marks skills not used, and re-matches in code (no AI call). */
    public JobView answer(String userId, String jobId, Answers in) {
        Job j = job(userId, jobId);
        if (j.requirementsOrEmpty().isEmpty()) {
            throw new ApiException(ErrorCode.JOB_NOT_ANALYZED);
        }
        ProofBankService.Snapshot snap = bank.snapshot(userId);
        Instant now = clock.instant();
        List<TransactWriteItem> writes = new ArrayList<>();
        List<Fact> facts = new ArrayList<>(snap.facts());
        Map<String, Requirement> reqs = new java.util.LinkedHashMap<>();
        j.requirementsOrEmpty().forEach(r -> reqs.put(r.id(), r));

        List<Answer> answers = in.answers() == null ? List.of() : in.answers();
        if (answers.size() > 30) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Too many answers", "Send at most 30 answers at once.");
        }
        Set<String> roleIds = new HashSet<>();
        snap.roles().forEach(r -> roleIds.add(r.roleId()));
        // One requirement can be proven by answers from several roles (e.g. "2+ years of web apps" at two jobs).
        Map<String, Set<String>> answered = new java.util.LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        int i = 0;
        for (Answer a : answers) {
            Requirement req = reqs.get(a.requirementId());
            if (req == null) {
                throw new ApiException(ErrorCode.NOT_FOUND, "Requirement");
            }
            if (a.roleId() == null || !roleIds.contains(a.roleId())) {
                throw new ApiException(ErrorCode.INVALID_REQUEST, "Role", "Pick the role where you did this.");
            }
            if (a.text() == null || a.text().strip().length() < 10) {
                throw new ApiException(ErrorCode.INVALID_REQUEST, "Short answer", "Write a sentence or two of proof.");
            }
            if (!seen.add(req.id() + "|" + a.roleId())) {
                throw new ApiException(ErrorCode.INVALID_REQUEST, "Same role twice",
                        "Give one answer per role for each requirement.");
            }
            Set<String> skills = new LinkedHashSet<>(req.skillsOrEmpty());
            skills.addAll(snap.catalog().scan(a.text()));
            Instant t = now.plusMillis(i++);
            Fact fact = new Fact(userId, Ids.ulid(), a.roleId(), a.text().strip(), skills.stream().limit(16).toList(),
                    ProofBankService.trim(a.metric()), "answer", true,
                    a.story() == null || a.story().isEmpty() ? null : a.story(), t, t);
            facts.add(fact);
            writes.add(store.facts.putTx(fact));
            answered.computeIfAbsent(req.id(), k -> new LinkedHashSet<>()).add(fact.factId());
        }
        answered.forEach((id, ids) -> {
            Requirement req = reqs.get(id);
            reqs.put(id, req.withMatch(MatchEngine.PROVEN, List.copyOf(ids), "answer").withSkipped(false));
        });
        Set<String> notUsed = new HashSet<>(snap.notUsed());
        if (in.notUsed() != null) {
            for (String name : in.notUsed()) {
                String slug = snap.catalog().slugOf(name);
                if (slug == null || notUsed.contains(slug)) {
                    continue;
                }
                notUsed.add(slug);
                Skill existing = snap.skills().stream().filter(s -> s.slug().equals(slug)).findFirst().orElse(null);
                writes.add(store.skills.putTx(new Skill(userId, slug, snap.catalog().nameOf(slug),
                        existing == null ? List.of() : existing.aliases(), true, now)));
            }
        }
        if (in.skip() != null) {
            in.skip().forEach(id -> reqs.computeIfPresent(id, (k, r) -> r.withSkipped(true)));
        }
        if (in.unskip() != null) {
            in.unskip().forEach(id -> reqs.computeIfPresent(id, (k, r) -> r.withSkipped(false)));
        }
        List<Requirement> matched = MatchEngine.applyAll(new ArrayList<>(reqs.values()), facts, notUsed);
        String status = MatchEngine.coverage(matched).unknown() > 0 ? "questions" : "ready";
        Job updated = j.withRequirements(matched, status, now);
        writes.add(store.jobs.putTx(updated, Store.jobVersion(j.version())));
        if (!store.transact(writes)) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
        return view(updated, bank.snapshot(userId));
    }
}
