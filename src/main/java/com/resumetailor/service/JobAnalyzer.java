package com.resumetailor.service;

import com.resumetailor.ai.AiContent;
import com.resumetailor.ai.AiSteps;
import com.resumetailor.domain.matching.MatchEngine;
import com.resumetailor.domain.matching.SkillCatalog;
import com.resumetailor.domain.model.AiRun;
import com.resumetailor.domain.model.Fact;
import com.resumetailor.domain.model.Job;
import com.resumetailor.domain.model.Requirement;
import com.resumetailor.domain.model.Role;
import com.resumetailor.domain.text.PiiRedactor;
import com.resumetailor.integration.JobPageFetcher;
import com.resumetailor.repository.Store;
import com.resumetailor.worker.RunHandler;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * job-analyze run: get the JD text (fetch a link if needed) → Extract → match in code → Match step
 * for what code could not decide → Ask step for what is still unknown.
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

        stage.accept("matching");
        reqs = new ArrayList<>(MatchEngine.applyAll(reqs, snap.facts(), snap.notUsed()));
        PiiRedactor redactor = new PiiRedactor(snap.profile());
        List<Fact> confirmed = snap.confirmedFacts();
        List<Requirement> unknown = reqs.stream().filter(r -> MatchEngine.UNKNOWN.equals(r.status())).toList();
        if (!unknown.isEmpty() && !confirmed.isEmpty()) {
            JsonNode m = ai.run(AiSteps.Step.MATCH, Map.of(
                    "requirements", unknown.stream().map(r -> Map.of("id", r.id(), "text", r.text(), "skills", r.skillsOrEmpty())).toList(),
                    "facts", confirmed.stream().limit(150).map(f -> Map.of("id", f.factId(), "text", redactor.redact(f.text()),
                            "skills", f.skillsOrEmpty())).toList()));
            Map<String, List<String>> linked = new HashMap<>();
            for (JsonNode match : m.path("matches")) {
                if (!"proven".equals(match.path("status").asString())) {
                    continue;
                }
                List<String> ids = new ArrayList<>();
                match.path("factIds").forEach(id -> ids.add(id.asString()));
                linked.put(match.path("id").asString(), ids);
            }
            // The model may only link facts; MatchEngine keeps the links that are real, confirmed facts.
            reqs = reqs.stream().map(r -> linked.containsKey(r.id()) && MatchEngine.UNKNOWN.equals(r.status())
                    ? r.withMatch(MatchEngine.UNKNOWN, linked.get(r.id()), "model") : r).toList();
            reqs = new ArrayList<>(MatchEngine.applyAll(reqs, snap.facts(), snap.notUsed()));
        }

        unknown = reqs.stream().filter(r -> MatchEngine.UNKNOWN.equals(r.status())).toList();
        if (!unknown.isEmpty()) {
            stage.accept("asking");
            List<Map<String, Object>> roles = new ArrayList<>();
            for (Role role : snap.roles()) {
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("roleId", role.roleId());
                r.put("company", redactor.redact(role.company()));
                r.put("title", role.title());
                r.put("start", role.start() == null ? "" : role.start());
                r.put("end", role.end() == null ? "present" : role.end());
                roles.add(r);
            }
            JsonNode q = ai.run(AiSteps.Step.ASK, Map.of(
                    "requirements", unknown.stream().map(r -> Map.of("id", r.id(), "text", r.text(), "skills", r.skillsOrEmpty())).toList(),
                    "roles", roles));
            Set<String> roleIds = new java.util.HashSet<>();
            snap.roles().forEach(r -> roleIds.add(r.roleId()));
            Map<String, JsonNode> byId = new HashMap<>();
            q.path("questions").forEach(x -> byId.put(x.path("id").asString(), x));
            reqs = reqs.stream().map(r -> {
                JsonNode x = byId.get(r.id());
                if (x == null) {
                    return r;
                }
                List<String> qs = new ArrayList<>();
                x.path("questions").forEach(s -> qs.add(s.asString()));
                String roleId = x.path("roleId").asString(null);
                return r.withQuestions(qs.stream().limit(3).toList(), roleIds.contains(roleId) ? roleId : null);
            }).toList();
        }

        stage.accept("saving");
        List<Requirement> finalReqs = reqs;
        String finalText = text;
        String status = MatchEngine.coverage(finalReqs).unknown() > 0 ? "questions" : "ready";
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
