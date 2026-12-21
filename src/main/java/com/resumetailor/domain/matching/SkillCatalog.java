package com.resumetailor.domain.matching;

import com.resumetailor.domain.model.Skill;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Normalizes skill names to slugs ("k8s" and "Kubernetes" both become "kubernetes") using the global
 * alias dictionary plus the user's own aliases. Pure Java: no AWS or Spring.
 */
public final class SkillCatalog {

    public record Entry(String slug, String name, List<String> aliases) {
    }

    private final Map<String, Entry> bySlug = new HashMap<>();
    private final Map<String, String> aliasToSlug = new HashMap<>();
    private final List<Pattern> scanPatterns = new ArrayList<>();
    private final List<String> scanSlugs = new ArrayList<>();

    public SkillCatalog(Map<String, Entry> global, Collection<Skill> userSkills) {
        global.values().forEach(this::add);
        if (userSkills != null) {
            for (Skill skill : userSkills) {
                Entry existing = bySlug.get(skill.slug());
                List<String> aliases = new ArrayList<>(existing == null ? List.of() : existing.aliases());
                if (skill.aliases() != null) {
                    aliases.addAll(skill.aliases());
                }
                add(new Entry(skill.slug(), existing != null ? existing.name()
                        : skill.name() == null ? skill.slug() : skill.name(), aliases));
            }
        }
    }

    private void add(Entry entry) {
        bySlug.put(entry.slug(), entry);
        aliasToSlug.put(key(entry.slug()), entry.slug());
        aliasToSlug.put(key(entry.name()), entry.slug());
        Set<String> terms = new LinkedHashSet<>();
        terms.add(entry.name());
        for (String alias : entry.aliases()) {
            aliasToSlug.put(key(alias), entry.slug());
            terms.add(alias);
        }
        for (String term : terms) {
            if (term.length() < 2 || term.equalsIgnoreCase("c") || term.equalsIgnoreCase("go")) {
                continue; // too ambiguous to find inside prose
            }
            scanPatterns.add(Pattern.compile("(?<![\\w.+#-])" + Pattern.quote(term) + "(?![\\w+#])",
                    Pattern.CASE_INSENSITIVE));
            scanSlugs.add(entry.slug());
        }
    }

    private static String key(String value) {
        return value.toLowerCase(Locale.ROOT).replaceAll("[\\s_]+", " ").trim();
    }

    /** "Node JS" → "nodejs"; unknown names become a new slug. */
    public String slugOf(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String known = aliasToSlug.get(key(name));
        return known != null ? known : slugify(name);
    }

    public static String slugify(String name) {
        String s = name.toLowerCase(Locale.ROOT).trim()
                .replace("c++", "cpp").replace("c#", "csharp").replace("+", "plus").replace("#", "sharp")
                .replace(".js", "js").replace(".", "")
                .replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
        return s.isEmpty() ? null : s;
    }

    public String nameOf(String slug) {
        Entry entry = bySlug.get(slug);
        return entry == null ? slug : entry.name();
    }

    public List<String> aliasesOf(String slug) {
        Entry entry = bySlug.get(slug);
        return entry == null ? List.of() : entry.aliases();
    }

    public boolean isKnown(String slug) {
        return bySlug.containsKey(slug);
    }

    public List<String> normalize(Collection<String> names) {
        Set<String> slugs = new LinkedHashSet<>();
        if (names != null) {
            for (String name : names) {
                String slug = slugOf(name);
                if (slug != null) {
                    slugs.add(slug);
                }
            }
        }
        return new ArrayList<>(slugs);
    }

    /** Skills mentioned anywhere in free text (used to tag facts and requirements). */
    public List<String> scan(String text) {
        Set<String> found = new LinkedHashSet<>();
        if (text != null) {
            for (int i = 0; i < scanPatterns.size(); i++) {
                Matcher m = scanPatterns.get(i).matcher(text);
                if (m.find()) {
                    found.add(scanSlugs.get(i));
                }
            }
        }
        return new ArrayList<>(found);
    }
}
