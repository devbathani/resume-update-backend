package com.resumetailor.domain.text;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads name, contacts and links from a resume's header block in code, with no AI, so the profile
 * exists before the first model call (TECHNICAL_PLAN.md §2.4). body is everything after the header.
 */
public final class HeaderExtractor {

    public record Header(String name, String email, String phone, String location, List<String> links) {
    }

    public record Result(Header header, String body) {
    }

    private static final Set<String> SECTION_WORDS = Set.of("summary", "profile", "objective", "experience",
            "work experience", "professional experience", "employment", "employment history", "work history",
            "education", "skills", "technical skills", "projects", "certifications", "achievements", "about",
            "about me", "career summary", "professional summary", "core competencies", "key skills");
    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+");
    private static final Pattern PHONE = Pattern.compile("\\+?\\(?\\d[\\d\\s().-]{8,16}\\d");
    private static final Pattern LINK = Pattern.compile(
            "(?i)(https?://\\S+|www\\.\\S+|(?:linkedin\\.com|github\\.com|gitlab\\.com|behance\\.net|dribbble\\.com)/\\S+)");

    private HeaderExtractor() {
    }

    public static boolean isSectionHeading(String line) {
        String t = line.trim().replaceAll("[:|•_*#-]+$", "").replaceAll("^[#*•\\s]+", "").trim();
        return !t.isEmpty() && t.length() <= 40 && SECTION_WORDS.contains(t.toLowerCase(Locale.ROOT));
    }

    public static Result extract(String text) {
        String[] lines = (text == null ? "" : text).replace("\r", "").split("\n");
        int end = 0;
        int nonEmpty = 0;
        for (int i = 0; i < lines.length; i++) {
            if (isSectionHeading(lines[i])) {
                end = i;
                break;
            }
            if (!lines[i].isBlank()) {
                nonEmpty++;
            }
            end = i + 1;
            if (nonEmpty >= 8) {
                break; // no heading found early: assume a short header
            }
        }
        List<String> headerLines = new ArrayList<>();
        for (int i = 0; i < end; i++) {
            if (!lines[i].isBlank()) {
                headerLines.add(lines[i].trim());
            }
        }
        String headerText = String.join("\n", headerLines);
        String email = first(EMAIL, headerText);
        String phone = null;
        Matcher pm = PHONE.matcher(headerText);
        while (pm.find()) {
            String digits = pm.group().replaceAll("\\D", "");
            if (digits.length() >= 10 && digits.length() <= 15) {
                phone = pm.group().trim();
                break;
            }
        }
        Set<String> links = new LinkedHashSet<>();
        Matcher lm = LINK.matcher(headerText);
        while (lm.find()) {
            links.add(lm.group().replaceAll("[),;|]+$", ""));
        }
        String name = null;
        String location = null;
        for (String line : headerLines) {
            String clean = line.replaceAll("[|•·]", " ").trim();
            boolean contact = EMAIL.matcher(line).find() || LINK.matcher(line).find() || PHONE.matcher(line).find();
            if (name == null && !contact && clean.split("\\s+").length <= 5 && clean.matches("[\\p{L} .'-]+")) {
                name = clean.replaceAll("\\s+", " ");
                continue;
            }
            if (name != null && location == null && !contact && clean.matches("[\\p{L} ,.'-]+") && clean.contains(",")
                    && clean.length() <= 60) {
                location = clean;
            }
        }
        StringBuilder body = new StringBuilder();
        for (int i = end; i < lines.length; i++) {
            body.append(lines[i]).append('\n');
        }
        return new Result(new Header(name, email, phone, location, new ArrayList<>(links)), body.toString().trim());
    }

    private static String first(Pattern p, String text) {
        Matcher m = p.matcher(text);
        return m.find() ? m.group() : null;
    }
}
