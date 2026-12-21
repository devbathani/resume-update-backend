package com.resumetailor.ai;

import com.resumetailor.domain.matching.SkillCatalog;
import com.resumetailor.domain.matching.SkillDictionary;
import com.resumetailor.domain.text.HeaderExtractor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic stand-in for Kimi (app.ai.provider=fake): simple text heuristics per step, so the
 * whole flow runs locally and in tests without a key or network. Output quality is basic on purpose.
 */
@Component
@ConditionalOnProperty(name = "app.ai.provider", havingValue = "fake")
public class FakeAgent implements AiAgent {

    private static final String MONTH = "(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\\.?";
    private static final Pattern DATE_RANGE = Pattern.compile("(?i)((?:" + MONTH + "\\s*,?\\s*)?\\d{4}|\\d{1,2}/\\d{4})"
            + "\\s*(?:-|–|—|to)\\s*((?:" + MONTH + "\\s*,?\\s*)?\\d{4}|\\d{1,2}/\\d{4}|present|current|now|till date)");
    private static final Pattern BULLET = Pattern.compile("^\\s*(?:[-•*▪◦●·‣]|–)\\s+(.*)$");
    private static final Pattern TITLE_WORDS = Pattern.compile("(?i)\\b(engineer|developer|lead|manager|intern|architect|"
            + "sde|consultant|analyst|designer|founder|cto|head|director|programmer|scientist|specialist|associate)\\b");
    private static final Pattern YEARS = Pattern.compile("(?i)(\\d{1,2})\\s*\\+?\\s*(?:-\\s*\\d{1,2}\\s*)?\\+?\\s*years?");
    private static final Set<String> STOP = Set.of("experience", "with", "using", "strong", "knowledge", "working",
            "ability", "understanding", "years", "skills", "should", "would", "about", "their", "other", "least",
            "including", "related", "building", "systems", "plus", "nice", "have", "good");

    private final JsonMapper json;
    private final SkillCatalog catalog;

    public FakeAgent(JsonMapper json, SkillDictionary dictionary) {
        this.json = json;
        this.catalog = dictionary.base();
    }

    @Override
    public JsonNode submit(AiRequest request) {
        JsonNode p = request.payload();
        return switch (request.operation()) {
            case "import" -> importResume(p.path("resume").asString(""));
            case "extract" -> extract(p.path("jobDescription").asString(""));
            case "match" -> match(p);
            case "ask" -> ask(p);
            case "rewrite" -> rewrite(p);
            case "fix" -> fix(p);
            default -> throw new AiException(com.resumetailor.web.error.ErrorCode.AI_PROVIDER_ERROR,
                    "Fake agent has no operation " + request.operation());
        };
    }

    private JsonNode importResume(String text) {
        ObjectNode out = json.createObjectNode();
        ArrayNode roles = out.putArray("roles");
        ArrayNode facts = out.putArray("facts");
        ArrayNode education = out.putArray("education");
        String section = "experience";
        String pendingHeader = null;
        ObjectNode lastFact = null;
        for (String raw : text.replace("\r", "").split("\n")) {
            String line = raw.strip();
            if (line.isEmpty()) {
                continue;
            }
            if (HeaderExtractor.isSectionHeading(line)) {
                String l = line.toLowerCase(Locale.ROOT);
                section = l.contains("project") ? "project" : l.contains("educat") ? "education"
                        : l.contains("skill") || l.contains("competenc") || l.contains("certif") ? "skip"
                        : l.contains("summary") || l.contains("objective") || l.contains("about") || l.contains("profile")
                        ? "skip" : "experience";
                pendingHeader = null;
                lastFact = null;
                continue;
            }
            if ("skip".equals(section)) {
                continue;
            }
            Matcher range = DATE_RANGE.matcher(line);
            Matcher bullet = BULLET.matcher(raw);
            if ("education".equals(section)) {
                if (line.matches("(?i).*(university|college|institute|school|iit|nit|academy).*")) {
                    ObjectNode e = education.addObject().put("school", range.find() ? line.substring(0, range.start())
                            .replaceAll("[|,–—-]+\\s*$", "").strip() : line);
                    if (range.find(0)) {
                        e.put("start", range.group(1)).put("end", range.group(2));
                    }
                }
                continue;
            }
            if (bullet.matches()) {
                if (roles.isEmpty()) {
                    continue;
                }
                String factText = bullet.group(1).strip();
                lastFact = facts.addObject().put("roleIndex", roles.size() - 1).put("text", factText);
                skills(lastFact, factText);
                continue;
            }
            if (range.find()) {
                String header = (line.substring(0, range.start()) + " " + line.substring(range.end()))
                        .replaceAll("[•·()]", " ").strip().replaceAll("[,|–—-]+$", "").strip();
                if (header.isEmpty() && pendingHeader != null) {
                    header = pendingHeader;
                }
                ObjectNode role = roles.addObject();
                String[] parts = header.split("\\s+(?:[|–—-]|at)\\s+|,\\s*", 2);
                String a = parts[0].replaceAll("^[|,]+|[|,]+$", "").strip();
                String b = parts.length > 1 ? parts[1].replaceAll("^[|,]+|[|,]+$", "").strip() : "";
                boolean aIsTitle = TITLE_WORDS.matcher(a).find();
                String company = b.isEmpty() ? a : aIsTitle ? b : a;
                String title = b.isEmpty() ? ("project".equals(section) ? a
                        : pendingHeader != null && !pendingHeader.equals(header) ? pendingHeader : "Engineer")
                        : aIsTitle ? a : b;
                role.put("company", company.isEmpty() ? "Company" : company).put("title", title)
                        .put("kind", "project".equals(section) ? "project" : "job")
                        .put("start", range.group(1)).put("end", range.group(2));
                pendingHeader = null;
                lastFact = null;
                continue;
            }
            if (lastFact != null && Character.isLowerCase(line.charAt(0))) {
                String joined = lastFact.path("text").asString() + " " + line;
                lastFact.put("text", joined);
                skills(lastFact, joined);
                continue;
            }
            if (!roles.isEmpty() && lastFact == null && pendingHeader == null
                    && "Engineer".equals(roles.get(roles.size() - 1).path("title").asString())) {
                ((ObjectNode) roles.get(roles.size() - 1)).put("title", line);
                continue;
            }
            pendingHeader = line;
        }
        return out;
    }

    private void skills(ObjectNode fact, String text) {
        ArrayNode s = fact.putArray("skills");
        catalog.scan(text).stream().limit(12).forEach(slug -> s.add(catalog.nameOf(slug)));
    }

    private JsonNode extract(String text) {
        ObjectNode out = json.createObjectNode();
        ArrayNode must = out.putArray("mustHaves");
        ArrayNode nice = out.putArray("niceToHaves");
        String mode = null;
        String title = null;
        for (String raw : text.replace("\r", "").split("\n")) {
            String line = raw.strip();
            if (line.isEmpty()) {
                continue;
            }
            if (title == null && line.length() <= 80) {
                title = line.replaceAll("^(?i)(job title|role|position)\\s*:\\s*", "");
                continue;
            }
            String lower = line.toLowerCase(Locale.ROOT);
            Matcher bullet = BULLET.matcher(raw);
            if (!bullet.matches() && line.length() <= 60) {
                if (lower.matches(".*(nice|bonus|preferred|plus|good to have|desirable).*")) {
                    mode = "nice";
                } else if (lower.matches(".*(requirement|qualification|must|what you|you have|you bring|skills|experience|looking for|you will).*")) {
                    mode = "must";
                }
                continue;
            }
            String item = bullet.matches() ? bullet.group(1).strip() : null;
            if (item == null || mode == null || item.length() < 3) {
                continue;
            }
            ArrayNode target = "nice".equals(mode) ? nice : must;
            if (target.size() >= ("nice".equals(mode) ? 10 : 15)) {
                continue;
            }
            ObjectNode r = target.addObject().put("text", item.length() > 300 ? item.substring(0, 300) : item);
            ArrayNode s = r.putArray("skills");
            catalog.scan(item).stream().limit(8).forEach(slug -> s.add(catalog.nameOf(slug)));
        }
        if (must.isEmpty()) {
            for (String slug : catalog.scan(text).stream().limit(8).toList()) {
                must.addObject().put("text", "Experience with " + catalog.nameOf(slug)).putArray("skills").add(catalog.nameOf(slug));
            }
        }
        if (must.isEmpty()) {
            must.addObject().put("text", "Experience building web applications").putArray("skills").add("REST APIs");
        }
        out.put("title", title == null ? "Untitled role" : title);
        Matcher company = Pattern.compile("\\b(?:at|At|Company:)[ \\t]+([A-Z][\\w&]*(?:[ \\t]+[A-Z][\\w&]*){0,3})").matcher(text);
        if (company.find()) {
            out.put("company", company.group(1).strip());
        }
        Matcher years = YEARS.matcher(text);
        if (years.find()) {
            out.put("yearsRequired", Math.min(40, Integer.parseInt(years.group(1))));
        }
        ArrayNode phrases = out.putArray("keyPhrases");
        catalog.scan(text).stream().limit(12).forEach(slug -> phrases.add(catalog.nameOf(slug)));
        return out;
    }

    private JsonNode match(JsonNode p) {
        ObjectNode out = json.createObjectNode();
        ArrayNode matches = out.putArray("matches");
        for (JsonNode req : p.path("requirements")) {
            Set<String> words = words(req.path("text").asString(""));
            ArrayNode ids = json.createArrayNode();
            for (JsonNode fact : p.path("facts")) {
                Set<String> fw = words(fact.path("text").asString(""));
                fw.retainAll(words);
                if (fw.size() >= 2 && ids.size() < 3) {
                    ids.add(fact.path("id").asString());
                }
            }
            ObjectNode m = matches.addObject().put("id", req.path("id").asString())
                    .put("status", ids.isEmpty() ? "unknown" : "proven");
            m.set("factIds", ids);
        }
        return out;
    }

    private static Set<String> words(String text) {
        Set<String> out = new LinkedHashSet<>();
        for (String w : text.toLowerCase(Locale.ROOT).split("[^a-z0-9+#.]+")) {
            if (w.length() >= 5 && !STOP.contains(w)) {
                out.add(w);
            }
        }
        return out;
    }

    private JsonNode ask(JsonNode p) {
        ObjectNode out = json.createObjectNode();
        ArrayNode qs = out.putArray("questions");
        String roleId = p.path("roles").path(0).path("roleId").asString(null);
        for (JsonNode req : p.path("requirements")) {
            String label = req.path("skills").path(0).asString(req.path("text").asString("this"));
            ObjectNode q = qs.addObject().put("id", req.path("id").asString());
            q.putArray("questions")
                    .add("Where did you use " + label + ", and what did you build with it?")
                    .add("What changed after it shipped? Add a number if you have one.");
            if (roleId != null) {
                q.put("roleId", roleId);
            }
        }
        return out;
    }

    private JsonNode rewrite(JsonNode p) {
        ObjectNode out = json.createObjectNode();
        ArrayNode bullets = out.putArray("bullets");
        for (JsonNode role : p.path("roles")) {
            for (JsonNode fact : role.path("facts")) {
                ObjectNode b = bullets.addObject().put("roleId", role.path("roleId").asString())
                        .put("text", clean(fact.path("text").asString()))
                        .put("isDesign", fact.path("design").asBoolean(false));
                b.putArray("factIds").add(fact.path("id").asString());
            }
        }
        List<String> skills = new ArrayList<>();
        p.path("provenSkills").forEach(s -> skills.add(s.asString()));
        int years = p.path("yearsOfExperience").asInt(0);
        String top = String.join(", ", skills.stream().limit(3).toList());
        out.put("summary", (years > 0 ? "Software engineer with " + years + "+ years of experience" : "Software engineer")
                + (top.isEmpty() ? " building reliable products." : " building products with " + top + "."));
        ArrayNode s = out.putArray("skills");
        skills.stream().limit(14).forEach(s::add);
        return out;
    }

    private JsonNode fix(JsonNode p) {
        ObjectNode out = json.createObjectNode();
        ArrayNode bullets = out.putArray("bullets");
        for (JsonNode b : p.path("bullets")) {
            JsonNode fact = b.path("facts").path(0);
            ObjectNode o = bullets.addObject().put("bulletId", b.path("bulletId").asString())
                    .put("text", clean(fact.path("text").asString(b.path("text").asString())));
            o.putArray("factIds").add(fact.path("id").asString());
        }
        return out;
    }

    /** Capitalizes, ensures an action verb and cuts to 2 lines at a word boundary. */
    static String clean(String text) {
        String t = text.strip().replaceAll("^[-•*▪◦●·‣–]\\s*", "").replaceAll("\\s+", " ").replaceAll("[.;]+$", "");
        if (t.isEmpty()) {
            return "Delivered work";
        }
        String first = t.split("[\\s,]+", 2)[0].toLowerCase(Locale.ROOT);
        if (!(first.endsWith("ed") || Set.of("built", "led", "ran", "cut", "won", "grew", "set", "made", "wrote", "drove")
                .contains(first))) {
            t = "Delivered " + Character.toLowerCase(t.charAt(0)) + t.substring(1);
        } else {
            t = Character.toUpperCase(t.charAt(0)) + t.substring(1);
        }
        t = t.replaceAll("\\.\\s+(?=[A-Z])", "; ");
        if (t.length() > 215) {
            t = t.substring(0, 215).replaceAll("\\s+\\S*$", "");
        }
        return t;
    }
}
