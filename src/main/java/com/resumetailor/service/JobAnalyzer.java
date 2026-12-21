package com.resumetailor.service;

import com.resumetailor.ai.AiContent;
import com.resumetailor.ai.AiSteps;
import com.resumetailor.domain.matching.MatchEngine;
import com.resumetailor.domain.matching.SkillCatalog;
import com.resumetailor.domain.model.AiRun;
import com.resumetailor.domain.model.Job;
import com.resumetailor.domain.model.Requirement;
import com.resumetailor.integration.JobPageFetcher;
import com.resumetailor.repository.Store;
import com.resumetailor.worker.RunHandler;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * job-analyze run: get the JD text (fetch a link if needed) → Extract (requirements and ATS keywords)
 * → match requirements against the resume in code. No questions: the next step is the rewrite.
 */
@Service
public class JobAnalyzer implements RunHandler {

    private final Store store;
    private final ProofBankService bank;
    private final UploadService uploads;
    private final JobPageFetcher fetcher;
    private final AiSteps ai;
    private final JsonMapper json;
    private final Clock clock;

    public JobAnalyzer(Store store, ProofBankService bank, UploadService uploads, JobPageFetcher fetcher, AiSteps ai,
                       JsonMapper json, Clock clock) {
        this.store = store;
        this.bank = bank;
        this.uploads = uploads;
        this.fetcher = fetcher;
        this.ai = ai;
        this.json = json;
        this.clock = clock;
    }

    @Override
    public String kind() {
        return JobService.KIND;
    }

    @Override
    public JsonNode execute(AiRun run, Consumer<String> stage) {
        String userId = run.userId();
        String jobId = run.refId();
        Job job = store.jobs.get(userId, jobId).orElse(null);
        if (job == null || job.revision() != run.revision()) {
            return json.createObjectNode().put("skipped", true);
        }
        String text = job.rawText();
        List<JsonNode> image = List.of();
        if ("link".equals(job.source()) && (text == null || text.isBlank())) {
            stage.accept("fetching");
            try {
                text = fetcher.fetchText(job.url());
            } catch (JobPageFetcher.FetchException e) {
                save(job, j -> new Job(j.userId(), j.jobId(), j.source(), j.rawText(), j.s3Key(), j.url(), j.title(),
                        j.company(), j.requirements(), j.keyPhrases(), j.yearsRequired(), "needs_paste", j.revision(),
                        j.version() + 1, j.lastRunId(), e.getMessage() + " Paste the job description instead.", j.createdAt(),
                        clock.instant()));
                return json.createObjectNode().put("needsPaste", true);
            }
        } else if ("image".equals(job.source())) {
            stage.accept("reading");
            String key = job.s3Key();
            byte[] bytes = uploads.read(userId, key);
            image = List.of(AiContent.image(mediaType(bytes), bytes));
        }

        stage.accept("extracting");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("jobDescription", text == null ? "(see the attached screenshot)" : text);
        JsonNode ex = ai.run(AiSteps.Step.EXTRACT, payload, image);

        ProofBankService.Snapshot snap = bank.snapshot(userId);
        SkillCatalog catalog = snap.catalog();
        List<Requirement> reqs = new ArrayList<>();
        int n = 0;
        for (String priority : List.of("must", "nice")) {
            for (JsonNode r : ex.path("must".equals(priority) ? "mustHaves" : "niceToHaves")) {
                String rt = r.path("text").asString("").strip();
                if (rt.isEmpty()) {
                    continue;
                }
                List<String> names = new ArrayList<>();
                r.path("skills").forEach(s -> names.add(s.asString()));
                Set<String> skills = new LinkedHashSet<>(catalog.normalize(names));
                skills.addAll(catalog.scan(rt));
                reqs.add(new Requirement("r" + (++n), rt, priority, skills.stream().limit(8).toList(),
                        MatchEngine.UNKNOWN, List.of(), List.of(), null, false, null));
            }
        }
        List<String> phrases = new ArrayList<>();
        ex.path("keyPhrases").forEach(p -> phrases.add(p.asString()));

        reqs = new ArrayList<>(MatchEngine.applyAll(reqs, snap.facts(), snap.notUsed()));

        stage.accept("saving");
        List<Requirement> finalReqs = reqs;
        String finalText = text;
        String status = "ready";
        Integer years = ex.has("yearsRequired") ? ex.path("yearsRequired").asInt() : null;
        boolean saved = save(job, j -> new Job(j.userId(), j.jobId(), j.source(), finalText, j.s3Key(), j.url(),
                blank(j.title()) ? ex.path("title").asString(null) : j.title(),
                blank(j.company()) ? ex.path("company").asString(null) : j.company(), finalReqs, phrases, years, status,
                j.revision(), j.version() + 1, j.lastRunId(), null, j.createdAt(), clock.instant()));
        return json.createObjectNode().put("saved", saved).put("requirements", finalReqs.size());
    }

    /** Writes only if the job is still on this run's revision (the user may have pasted new text meanwhile). */
    private boolean save(Job original, java.util.function.UnaryOperator<Job> change) {
        for (int attempt = 0; attempt < 3; attempt++) {
            Job current = store.jobs.get(original.userId(), original.jobId()).orElse(null);
            if (current == null || current.revision() != original.revision()) {
                return false;
            }
            if (store.jobs.put(change.apply(current), Store.jobVersion(current.version()))) {
                return true;
            }
        }
        return false;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    static String mediaType(byte[] b) {
        if (b.length > 3 && (b[0] & 0xff) == 0x89 && b[1] == 'P') {
            return "image/png";
        }
        if (b.length > 2 && (b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xd8) {
            return "image/jpeg";
        }
        return "image/webp";
    }

    static Instant now(Clock clock) {
        return clock.instant();
    }
}
