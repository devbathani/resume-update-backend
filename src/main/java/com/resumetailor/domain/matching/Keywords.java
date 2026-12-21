package com.resumetailor.domain.matching;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Which job keywords a piece of text mentions. Pure functions: no AWS, Spring or AI. */
public final class Keywords {

    private Keywords() {
    }

    /**
     * True when text has the keyword as a whole term, ignoring case ("Node.js", "CI/CD" and "C++"
     * work), or names the same skill under another alias the catalog knows (ReactJS and React.js).
     */
    public static boolean mentions(String text, String keyword, SkillCatalog catalog) {
        if (text == null || keyword == null || keyword.isBlank()) {
            return false;
        }
        if (term(keyword).matcher(text).find()) {
            return true;
        }
        if (catalog != null) {
            String slug = catalog.slugOf(keyword);
            if (slug != null && catalog.scan(text).contains(slug)) {
                return true;
            }
        }
        // "CI/CD pipelines" is met by "CI/CD": one generic last word is dropped, and only when what is
        // left is a skill the catalog knows (so "Customer experience" never shrinks to "Customer").
        String core = GENERIC_TAIL.matcher(keyword.strip()).replaceFirst("").strip();
        if (catalog == null || core.equals(keyword.strip()) || core.isEmpty()) {
            return false;
        }
        String coreSlug = catalog.slugOf(core);
        if (coreSlug == null || !catalog.isKnown(coreSlug)) {
            return false;
        }
        return term(core).matcher(text).find() || catalog.scan(text).contains(coreSlug);
    }

    private static final Pattern GENERIC_TAIL = Pattern.compile(
            "(?i)\\s+(pipelines?|development|frameworks?|services?|platforms?|tools?|tooling|stack|skills?|experience)$");

    /** True when text has the keyword spelled exactly as given (whole term, any case), not just an alias. */
    public static boolean exact(String text, String keyword) {
        return text != null && keyword != null && !keyword.isBlank() && term(keyword).matcher(text).find();
    }

    /** Keywords in the new text that the old text did not have, in keyword order. */
    public static List<String> added(String before, String after, Collection<String> keywords, SkillCatalog catalog) {
        List<String> out = new ArrayList<>();
        Set<String> seen = new java.util.HashSet<>();
        for (String k : keywords) {
            if (k == null || !seen.add(k.toLowerCase(Locale.ROOT))) {
                continue;
            }
            if (mentions(after, k, catalog) && !mentions(before, k, catalog)) {
                out.add(k);
            }
        }
        return out;
    }

    private static Pattern term(String keyword) {
        return Pattern.compile("(?<![A-Za-z0-9])" + Pattern.quote(keyword.strip()) + "(?![A-Za-z0-9])",
                Pattern.CASE_INSENSITIVE);
    }
}
