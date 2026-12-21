package com.resumetailor.service;

import com.resumetailor.domain.ats.AtsScorer;
import com.resumetailor.domain.matching.Keywords;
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

    public record JobView(String jobId, String source, String url, String title, String company, String status,
                          String error, long revision, String rawText, boolean hasImage, List<Requirement> requirements,
                          List<String> keyPhrases, Integer yearsRequired, int experienceMonths,
                          MatchEngine.Coverage coverage, String lastRunId, Instant createdAt, Instant updatedAt,
                          List<String> keywordsFound, List<String> keywordsMissing, AtsScorer.AtsScore ats) {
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
            return new JobSummary(j.jobId(), j.source(), j.title(), j.company(), shownStatus(j).status(), MatchEngine.coverage(reqs),
                    j.createdAt(), j.updatedAt());
        }).toList();
    }

    public Job job(String userId, String jobId) {
        return store.jobs.get(userId, jobId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "Job"));
    }

    public JobView get(String userId, String jobId) {
        return view(job(userId, jobId), bank.snapshot(userId));
    }

    /**
     * Requirements and keywords are re-matched on every read, so resume edits show immediately.
     * keyPhrases holds the job's ATS keywords; each is found or missing in the current resume.
     */
    public JobView view(Job job, ProofBankService.Snapshot snap) {
        List<Requirement> reqs = MatchEngine.applyAll(job.requirementsOrEmpty(), snap.facts(), snap.notUsed());
        int months = ExperienceCalculator.months(snap.roles(), YearMonth.now(clock.withZone(ZoneOffset.UTC)));
        Shown shown = shownStatus(job);
        String status = shown.status();
        String error = shown.error();
        String resume = resumeText(snap);
        List<String> found = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (String k : job.keyPhrases() == null ? List.<String>of() : job.keyPhrases()) {
            (Keywords.mentions(resume, k, snap.catalog()) ? found : missing).add(k);
        }
        return new JobView(job.jobId(), job.source(), job.url(), job.title(), job.company(), status, error,
                job.revision(), job.rawText(), job.s3Key() != null, reqs, job.keyPhrases(), job.yearsRequired(), months,
                MatchEngine.coverage(reqs), job.lastRunId(), job.createdAt(), job.updatedAt(), found, missing,
                ats(job, snap, months));
    }

    record Shown(String status, String error) {
    }

    /**
     * The status to show. A run that failed or went stale leaves the job saying "analyzing": it is reported as
     * failed, with the run's message, so it can be retried. Jobs from before proof questions were removed may
     * still say "questions".
     */
    Shown shownStatus(Job job) {
        if ("questions".equals(job.status())) {
            return new Shown("ready", job.error());
        }
        if ("analyzing".equals(job.status()) && job.lastRunId() != null) {
            AiRun run = store.runs.get(job.userId(), job.lastRunId()).map(r -> runs.get(job.userId(), r.runId())).orElse(null);
            if (run == null || "failed".equals(run.status())) {
                String message = run != null && run.error() != null && run.error().message() != null
                        ? run.error().message() : "The analysis stopped before it finished.";
                return new Shown("failed", message);
            }
        }
        return new Shown(job.status(), job.error());
    }

    /** The "before" ATS estimate: the imported resume against this job (TECHNICAL_PLAN.md §12). */
    static AtsScorer.AtsScore ats(Job job, ProofBankService.Snapshot snap, int months) {
        if (job.title() == null && (job.keyPhrases() == null || job.keyPhrases().isEmpty())) {
            return null;
        }
        return AtsScorer.score(resumeTextFor(snap), jobText(job, snap.catalog()), snap.catalog(), months);
    }

    public static AtsScorer.JobText jobText(Job job, SkillCatalog catalog) {
        return new AtsScorer.JobText(job.title(), ResumeService.keywords(job, catalog), job.requirementsOrEmpty(),
                job.yearsRequired());
    }

    /** Old proof answers are left out, as they are when a resume is written. */
    private static AtsScorer.ResumeText resumeTextFor(ProofBankService.Snapshot snap) {
        StringBuilder bullets = new StringBuilder();
        snap.facts().stream().filter(f -> !"answer".equals(f.source())).forEach(f -> bullets.append(f.text()).append('\n'));
        StringBuilder skills = new StringBuilder();
        snap.profile().skillGroupsOrEmpty().forEach(g -> skills.append(String.join(", ", g.itemsOrEmpty())).append('\n'));
        List<String> titles = snap.roles().stream().map(r -> r.title()).filter(t -> t != null).toList();
        return new AtsScorer.ResumeText(snap.profile().summary(), titles, bullets.toString(), skills.toString());
    }

    /** Everything the current resume says: summary, bullets and skills. */
    static String resumeText(ProofBankService.Snapshot snap) {
        StringBuilder b = new StringBuilder();
        snap.roles().forEach(r -> b.append(r.title() == null ? "" : r.title()).append('\n'));
        if (snap.profile().summary() != null) {
            b.append(snap.profile().summary()).append('\n');
        }
        snap.facts().forEach(f -> b.append(f.text()).append('\n'));
        snap.profile().skillGroupsOrEmpty().forEach(g -> b.append(String.join(", ", g.itemsOrEmpty())).append('\n'));
        return b.toString();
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
}
