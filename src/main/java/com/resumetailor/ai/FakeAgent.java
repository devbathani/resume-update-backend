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
        ArrayNode skillGroups = out.putArray("skillGroups");
        StringBuilder summary = new StringBuilder();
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
                        : l.contains("skill") || l.contains("competenc") ? "skills"
                        : l.contains("certif") ? "skip"
                        : l.contains("summary") || l.contains("objective") || l.contains("about") || l.contains("profile")
                        ? "summary" : "experience";
                pendingHeader = null;
                lastFact = null;
                continue;
            }
            if ("skip".equals(section)) {
                continue;
            }
            if ("summary".equals(section)) {
                summary.append(summary.isEmpty() ? "" : " ").append(line);
                continue;
            }
            if ("skills".equals(section)) {
                skillLine(skillGroups, line.replaceAll("^[-•*▪◦●·‣–]\\s*", ""));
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
        if (!summary.isEmpty()) {
            out.put("summary", summary.toString());
        }
        return out;
    }

    /** "Cloud & DevOps: AWS (EC2, Lambda), Docker" → one group; a line with no heading joins "Skills". */
    private static void skillLine(ArrayNode groups, String line) {
        int colon = line.indexOf(':');
        String category = colon > 0 && colon < 40 ? line.substring(0, colon).strip() : "Skills";
        String rest = colon > 0 && colon < 40 ? line.substring(colon + 1) : line;
        ObjectNode group = null;
        for (JsonNode g : groups) {
            if (g.path("category").asString().equals(category)) {
                group = (ObjectNode) g;
            }
        }
        if (group == null) {
            group = groups.addObject().put("category", category);
            group.putArray("items");
        }
        ArrayNode items = (ArrayNode) group.path("items");
        for (String item : splitItems(rest)) {
            items.add(item);
        }
    }

    /** Splits on commas outside parentheses, so "AWS (EC2, S3)" stays one item. */
    static List<String> splitItems(String text) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int depth = 0;
        for (char c : text.toCharArray()) {
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth = Math.max(0, depth - 1);
            }
            if (c == ',' && depth == 0) {
                if (!cur.toString().isBlank()) {
                    out.add(cur.toString().strip());
                }
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        if (!cur.toString().isBlank()) {
            out.add(cur.toString().strip());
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
        catalog.scan(text).stream().limit(30).forEach(slug -> phrases.add(catalog.nameOf(slug)));
        return out;
    }

    /**
     * One bullet per source bullet, cleaned. The first bullet of each role gains the first keyword no
     * bullet mentions yet, so the flow has an added keyword to highlight.
     */
    private JsonNode rewrite(JsonNode p) {
        ObjectNode out = json.createObjectNode();
        ArrayNode bullets = out.putArray("bullets");
        List<String> keywords = new ArrayList<>();
        p.path("keywords").forEach(k -> keywords.add(k.asString()));
        Set<String> used = new LinkedHashSet<>();
        for (JsonNode role : p.path("roles")) {
            boolean first = true;
            for (JsonNode bullet : role.path("bullets")) {
                String text = clean(bullet.path("text").asString());
                if (first) {
                    String lower = text.toLowerCase(Locale.ROOT);
                    for (String k : keywords) {
                        if (!used.contains(k) && !lower.contains(k.toLowerCase(Locale.ROOT)) && text.length() + k.length() < 200) {
                            text = text + " using " + k;
                            used.add(k);
                            break;
                        }
                    }
                    first = false;
                }
                ObjectNode b = bullets.addObject().put("roleId", role.path("roleId").asString()).put("text", text);
                b.putArray("factIds").add(bullet.path("id").asString());
            }
        }
        // Like the real prompt: keep the years the current summary states, and add none of its own.
        Matcher stated = YEARS.matcher(p.path("summary").asString(""));
        String top = String.join(", ", keywords.stream().limit(3).toList());
        String role = p.path("jobTitle").asString("").isBlank() ? "Software engineer" : p.path("jobTitle").asString();
        out.put("summary", (stated.find() ? role + " with " + stated.group().strip() + " of experience" : role)
                + (top.isEmpty() ? " building reliable products." : " building products with " + top + "."));
        ArrayNode additions = out.putArray("skillAdditions");
        JsonNode firstGroup = p.path("skillGroups").path(0);
        if (!firstGroup.isMissingNode()) {
            Set<String> listed = new LinkedHashSet<>();
            p.path("skillGroups").forEach(g -> g.path("items").forEach(i -> listed.add(i.asString().toLowerCase(Locale.ROOT))));
            ObjectNode add = additions.addObject().put("category", firstGroup.path("category").asString());
            ArrayNode items = add.putArray("items");
            keywords.stream().filter(k -> !listed.contains(k.toLowerCase(Locale.ROOT))).limit(2).forEach(items::add);
        }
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
