package com.resumetailor.domain.text;

import com.resumetailor.domain.model.Profile;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Replaces personal details with tokens before any model call (TECHNICAL_PLAN.md §2.4), and finds
 * them in model output. Real values are added only when the PDF is rendered.
 */
public final class PiiRedactor {

    public static final List<String> TOKENS = List.of("[NAME]", "[EMAIL]", "[PHONE]", "[LINK]", "[CLIENT]");

    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+");
    private static final Pattern URL = Pattern.compile(
            "(?i)\\b(https?://\\S+|www\\.\\S+|(?:linkedin|github|gitlab|twitter|x)\\.com/\\S+)");
    private static final Pattern PHONE_CANDIDATE = Pattern.compile("\\+?\\(?\\d[\\d\\s().-]{8,18}\\d");
    private static final Pattern YEAR_RANGE = Pattern.compile("^\\d{4}\\s*[-–—]\\s*\\d{4}$");

    private final List<Pattern> names = new ArrayList<>();
    private final List<Pattern> clients = new ArrayList<>();
    private final String phoneDigits;

    public PiiRedactor(Profile profile) {
        String name = profile == null ? null : profile.name();
        if (name != null && !name.isBlank()) {
            String full = name.trim();
            names.add(Pattern.compile("(?i)\\b" + Pattern.quote(full) + "\\b"));
            String[] parts = full.split("\\s+");
            if (parts.length > 1) {
                String last = parts[parts.length - 1];
                if (last.length() >= 3) {
                    names.add(Pattern.compile("(?i)\\b" + Pattern.quote(last) + "\\b"));
                }
                // First names can be ordinary words ("Dev"), so only the exact capitalized form.
                if (parts[0].length() >= 3) {
                    names.add(Pattern.compile("\\b" + Pattern.quote(parts[0]) + "\\b(?![ -]?(?:Ops|ops|tools|Tools))"));
                }
            }
        }
        if (profile != null && profile.neverSend() != null) {
            for (String term : profile.neverSend()) {
                if (term != null && term.trim().length() >= 2) {
                    clients.add(Pattern.compile("(?i)(?<![\\w])" + Pattern.quote(term.trim()) + "(?![\\w])"));
                }
            }
        }
        String phone = profile == null ? null : profile.phone();
        this.phoneDigits = phone == null ? "" : phone.replaceAll("\\D", "");
    }

    public String redact(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String out = EMAIL.matcher(text).replaceAll("[EMAIL]");
        out = URL.matcher(out).replaceAll("[LINK]");
        out = replacePhones(out);
        for (Pattern p : clients) {
            out = p.matcher(out).replaceAll("[CLIENT]");
        }
        for (Pattern p : names) {
            out = p.matcher(out).replaceAll("[NAME]");
        }
        return out;
    }

    private String replacePhones(String text) {
        Matcher m = PHONE_CANDIDATE.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String candidate = m.group();
            String digits = candidate.replaceAll("\\D", "");
            boolean isPhone = (digits.length() >= 10 && digits.length() <= 15 && !YEAR_RANGE.matcher(candidate.trim()).matches()
                    && (candidate.startsWith("+") || candidate.contains(" ") || candidate.contains("-") || digits.length() == 10))
                    || (!phoneDigits.isEmpty() && digits.endsWith(phoneDigits.length() > 10
                    ? phoneDigits.substring(phoneDigits.length() - 10) : phoneDigits) && digits.length() >= 10);
            m.appendReplacement(sb, Matcher.quoteReplacement(isPhone ? "[PHONE]" : candidate));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** Personal details or "never send" terms found in model output. */
    public List<String> leaks(String output) {
        Set<String> found = new LinkedHashSet<>();
        if (output == null) {
            return List.of();
        }
        for (String token : TOKENS) {
            if (output.contains(token)) {
                found.add(token);
            }
        }
        if (EMAIL.matcher(output).find()) {
            found.add("an email address");
        }
        if (URL.matcher(output).find()) {
            found.add("a link");
        }
        if (!replacePhones(output).equals(output)) {
            found.add("a phone number");
        }
        for (Pattern p : clients) {
            Matcher m = p.matcher(output);
            if (m.find()) {
                found.add("\"" + m.group() + "\" (never send)");
            }
        }
        if (!names.isEmpty() && names.get(0).matcher(output).find()) {
            found.add("your name");
        }
        return new ArrayList<>(found);
    }

    public static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }
}
