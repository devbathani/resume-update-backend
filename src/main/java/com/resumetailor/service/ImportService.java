package com.resumetailor.service;

import com.resumetailor.ai.AiSteps;
import com.resumetailor.domain.matching.SkillCatalog;
import com.resumetailor.domain.model.AiRun;
import com.resumetailor.domain.model.Fact;
import com.resumetailor.domain.model.Profile;
import com.resumetailor.domain.model.Role;
import com.resumetailor.domain.model.SkillGroup;
import com.resumetailor.domain.resume.Dates;
import com.resumetailor.domain.text.HeaderExtractor;
import com.resumetailor.domain.text.PiiRedactor;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Resume → profile header (code, no AI) → roles, one fact per bullet, summary and skill groups (Import
 * step on the redacted body). Re-importing replaces the bullets the last import saved.
 */
@Service
public class ImportService implements RunHandler {

    public static final String KIND = "profile-import";
    private static final int MAX_CHARS = 30_000;

    public record HeaderResult(HeaderExtractor.Header header, int bodyChars) {
    }

    private final ProofBankService bank;
    private final UploadService uploads;
    private final RunService runs;
    private final AiSteps ai;
    private final Store store;
    private final JsonMapper json;
    private final Clock clock;

    public ImportService(ProofBankService bank, UploadService uploads, RunService runs, AiSteps ai, Store store,
                         JsonMapper json, Clock clock) {
        this.bank = bank;
        this.uploads = uploads;
        this.runs = runs;
        this.ai = ai;
        this.store = store;
        this.json = json;
        this.clock = clock;
    }

    public String resumeText(String userId, String text, String s3Key) {
        String out;
        if (s3Key != null && !s3Key.isBlank()) {
            try {
                out = PdfRenderer.text(uploads.read(userId, s3Key));
            } catch (IllegalArgumentException e) {
                throw new ApiException(ErrorCode.UNSUPPORTED_FILE, "Bad PDF", "That PDF could not be read. Paste the text instead.");
            }
        } else {
            out = text;
        }
        if (out == null || out.isBlank() || out.strip().length() < 40) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "No text",
                    "That resume has almost no text. If it is a scanned PDF, paste the text instead.");
        }
        return out.length() > MAX_CHARS ? out.substring(0, MAX_CHARS) : out;
    }

    public HeaderResult header(String userId, String text, String s3Key) {
        HeaderExtractor.Result r = HeaderExtractor.extract(resumeText(userId, text, s3Key));
        return new HeaderResult(r.header(), r.body().length());
    }

    public AiRun start(String userId, String text, String s3Key) {
        Profile profile = bank.profile(userId);
        if (!profile.hasIdentity()) {
            throw new ApiException(ErrorCode.PROFILE_REQUIRED);
        }
        String body = resumeText(userId, text, s3Key);
        return runs.start(userId, KIND, Ids.sha256(body).substring(0, 16), 0,
                json.createObjectNode().put("text", body));
    }

    @Override
    public String kind() {
        return KIND;
    }

    @Override
    public JsonNode execute(AiRun run, Consumer<String> stage) {
        String userId = run.userId();
        ProofBankService.Snapshot snap = bank.snapshot(userId);
        if (!snap.profile().hasIdentity()) {
            throw new ApiException(ErrorCode.PROFILE_REQUIRED);
        }
        stage.accept("reading");
        HeaderExtractor.Result parsed = HeaderExtractor.extract(run.input().path("text").asString(""));
        String body = parsed.body();
        // Redact the saved profile and whatever the resume's own header says, in case the two differ.
        HeaderExtractor.Header h = parsed.header();
        PiiRedactor fromHeader = new PiiRedactor(new Profile(userId, h.name(), h.email(), h.phone(), null,
                h.links() == null ? List.of() : h.links(), List.of(), List.of(), null, null, List.of()));
        PiiRedactor redactor = new PiiRedactor(snap.profile());
        stage.accept("extracting");
        JsonNode out = ai.run(AiSteps.Step.IMPORT, Map.of("resume", redactor.redact(fromHeader.redact(body))));

        stage.accept("saving");
        Instant now = clock.instant();
        SkillCatalog catalog = snap.catalog();
        // Reuse a role that already exists (same company and title), so re-importing adds no duplicates.
        Map<String, Role> existing = new HashMap<>();
        snap.roles().forEach(r -> existing.put(key(r.company(), r.title()), r));
        List<Role> roles = new ArrayList<>();
        int jobIndex = 0;
        int created = 0;
        for (JsonNode r : out.path("roles")) {
            String company = r.path("company").asString("").strip();
            String title = r.path("title").asString("").strip();
            if (company.contains("[") || title.contains("[")) {
                company = company.replaceAll("\\[[A-Z]+]", "").strip();
                title = title.replaceAll("\\[[A-Z]+]", "").strip();
            }
            if (company.isEmpty() && title.isEmpty()) {
                roles.add(null);
                continue;
            }
            Role role = existing.get(key(company, title));
            if (role == null) {
                String kind = "project".equals(r.path("kind").asString()) ? "project" : "job";
                int limit = "project".equals(kind) ? 2 : switch (jobIndex) {
                    case 0, 1 -> 4;
                    case 2 -> 3;
                    default -> 2;
                };
                if ("job".equals(kind)) {
                    jobIndex++;
                }
                String end = r.path("end").asString(null);
                role = new Role(userId, Ids.ulid(), company.isEmpty() ? title : company, title.isEmpty() ? company : title,
                        kind, ProofBankService.trim(r.path("location").asString(null)), Dates.normalize(r.path("start").asString(null)),
                        Dates.isPresent(end) ? null : Dates.normalize(end), limit, roles.size(), now);
                store.roles.put(role);
                existing.put(key(company, title), role);
                created++;
            }
            roles.add(role);
        }
        // Re-import replaces earlier resume bullets instead of adding a second copy of each.
        List<software.amazon.awssdk.services.dynamodb.model.TransactWriteItem> deletes = new ArrayList<>();
        snap.facts().stream().filter(f -> "resume".equals(f.source()))
                .forEach(f -> deletes.add(store.facts.deleteTx(userId, f.factId())));
        for (int i = 0; i < deletes.size(); i += 90) {
            store.transact(deletes.subList(i, Math.min(deletes.size(), i + 90)));
        }
        int facts = 0;
        for (JsonNode f : out.path("facts")) {
            int index = f.path("roleIndex").asInt(-1);
            if (index < 0 || index >= roles.size() || roles.get(index) == null) {
                continue;
            }
            String text = f.path("text").asString("").strip();
            if (text.length() < 3) {
                continue;
            }
            List<String> names = new ArrayList<>();
            f.path("skills").forEach(s -> names.add(s.asString()));
            Instant t = now.plusMillis(facts);
            store.facts.put(new Fact(userId, Ids.ulid(), roles.get(index).roleId(), text,
                    ProofBankService.skills(catalog, names, text), ProofBankService.trim(f.path("metric").asString(null)),
                    "resume", true, null, t, t));
            facts++;
        }
        Profile p = snap.profile();
        List<Profile.Education> edu = p.education();
        if (out.path("education").size() > 0) {
            edu = new ArrayList<>();
            for (JsonNode e : out.path("education")) {
                String school = e.path("school").asString("").strip();
                if (!school.isEmpty()) {
                    edu.add(new Profile.Education(school, ProofBankService.trim(e.path("degree").asString(null)),
                            ProofBankService.trim(e.path("start").asString(null)), ProofBankService.trim(e.path("end").asString(null)), null));
                }
            }
        }
        String summary = ProofBankService.trim(out.path("summary").asString(null));
        List<SkillGroup> groups = skillGroups(out.path("skillGroups"));
        store.profiles.put(new Profile(p.userId(), p.name(), p.email(), p.phone(), p.location(), p.links(), edu,
                p.neverSend(), now, summary != null ? summary : p.summary(),
                groups.isEmpty() ? p.skillGroupsOrEmpty() : groups));
        return json.createObjectNode().put("rolesCreated", created).put("factsCreated", facts)
                .put("skillGroups", groups.size());
    }

    /** The skills section as written: categories and items keep their order; blanks and repeats are dropped. */
    static List<SkillGroup> skillGroups(JsonNode node) {
        List<SkillGroup> out = new ArrayList<>();
        java.util.Set<String> categories = new java.util.HashSet<>();
        for (JsonNode g : node) {
            String category = g.path("category").asString("").replaceAll("\\[[A-Z]+]", "").strip();
            if (category.isEmpty() || !categories.add(category.toLowerCase(Locale.ROOT))) {
                continue;
            }
            java.util.Set<String> seen = new java.util.HashSet<>();
            List<String> items = new ArrayList<>();
            g.path("items").forEach(i -> {
                String item = i.asString("").strip();
                if (!item.isEmpty() && !item.contains("[") && seen.add(item.toLowerCase(Locale.ROOT))) {
                    items.add(item);
                }
            });
            if (!items.isEmpty()) {
                out.add(new SkillGroup(category, items, null));
            }
        }
        return out;
    }

    private static String key(String company, String title) {
        return (company + "|" + title).toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").strip();
    }
}
