package com.resumetailor.domain.resume;

import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Role dates are "YYYY-MM" strings; this parses the many ways resumes and models write them. */
public final class Dates {

    private static final Map<String, Integer> MONTHS = Map.ofEntries(
            Map.entry("jan", 1), Map.entry("feb", 2), Map.entry("mar", 3), Map.entry("apr", 4), Map.entry("may", 5),
            Map.entry("jun", 6), Map.entry("jul", 7), Map.entry("aug", 8), Map.entry("sep", 9), Map.entry("oct", 10),
            Map.entry("nov", 11), Map.entry("dec", 12));
    private static final Pattern ISO = Pattern.compile("^(\\d{4})[-/.](\\d{1,2})");
    private static final Pattern MONTH_YEAR = Pattern.compile("(?i)([a-z]{3})[a-z]*\\.?\\s*,?\\s*(\\d{4})");
    private static final Pattern MM_YYYY = Pattern.compile("^(\\d{1,2})[-/.](\\d{4})$");
    private static final Pattern YEAR = Pattern.compile("^(\\d{4})$");
    private static final DateTimeFormatter DISPLAY = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH);

    private Dates() {
    }

    /** @return "YYYY-MM", or null for blank / present / unparseable */
    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.isEmpty() || s.matches("(?i)present|current|now|till date|today|ongoing")) {
            return null;
        }
        Matcher m = ISO.matcher(s);
        if (m.find()) {
            return format(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
        }
        m = MM_YYYY.matcher(s);
        if (m.find()) {
            return format(Integer.parseInt(m.group(2)), Integer.parseInt(m.group(1)));
        }
        m = MONTH_YEAR.matcher(s);
        if (m.find()) {
            Integer month = MONTHS.get(m.group(1).toLowerCase(Locale.ROOT));
            if (month != null) {
                return format(Integer.parseInt(m.group(2)), month);
            }
        }
        m = YEAR.matcher(s);
        if (m.find()) {
            return format(Integer.parseInt(m.group(1)), 1);
        }
        return null;
    }

    public static boolean isPresent(String raw) {
        return raw == null || raw.isBlank() || raw.trim().matches("(?i)present|current|now|till date|today|ongoing");
    }

    private static String format(int year, int month) {
        if (year < 1950 || year > 2100 || month < 1 || month > 12) {
            return null;
        }
        return String.format("%04d-%02d", year, month);
    }

    public static YearMonth parse(String yyyyMm) {
        return yyyyMm == null ? null : YearMonth.parse(yyyyMm);
    }

    public static String display(String yyyyMm) {
        return yyyyMm == null ? "Present" : YearMonth.parse(yyyyMm).format(DISPLAY);
    }
}
