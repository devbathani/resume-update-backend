package com.resumetailor.pdf;

import com.resumetailor.domain.model.Bullet;
import com.resumetailor.domain.model.SkillGroup;
import com.resumetailor.domain.model.Profile;
import com.resumetailor.domain.model.ResumeContent;
import com.resumetailor.domain.resume.Dates;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The resume as XHTML: header (from the profile, added here and never sent to the model),
 * 2-line summary, experience, projects, skills, education. One column, standard headings.
 */
public final class ResumeHtml {

    public static final String CSS = loadCss();
    private static final Map<Character, String> REPLACE = Map.of('→', "->", '≈', "~", '✓', "", '✕', "x",
            '≥', ">=", '≤', "<=", '×', "x", '−', "-");

    private ResumeHtml() {
    }

    private static String loadCss() {
        try (InputStream in = ResumeHtml.class.getResourceAsStream("/pdf/resume.css")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static String render(Profile profile, ResumeContent content) {
        StringBuilder h = new StringBuilder(8192);
        h.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!DOCTYPE html>\n<html xmlns=\"http://www.w3.org/1999/xhtml\" lang=\"en\"><head><meta charset=\"UTF-8\"/><title>")
                .append(esc(profile.name() == null ? "Resume" : profile.name() + " resume"))
                .append("</title><style>").append(CSS).append("</style></head><body><div class=\"page\">");
        h.append("<h1>").append(esc(profile.name())).append("</h1>");
        List<String> contacts = new ArrayList<>();
        add(contacts, profile.location());
        add(contacts, profile.phone());
        add(contacts, profile.email());
        if (profile.links() != null) {
            profile.links().forEach(l -> add(contacts, l.replaceFirst("^https?://(www\\.)?", "")));
        }
        h.append("<div class=\"contact\">");
        for (int i = 0; i < contacts.size(); i++) {
            if (i > 0) {
                h.append("<span class=\"sep\">|</span>");
            }
            h.append(esc(contacts.get(i)));
        }
        h.append("</div>");

        if (content.summary() != null && !content.summary().isBlank()) {
            h.append("<h2>Summary</h2><p class=\"summary\">").append(esc(content.summary())).append("</p>");
        }
        List<ResumeContent.ResumeRole> jobs = content.roles().stream().filter(r -> !"project".equals(r.kind())).toList();
        List<ResumeContent.ResumeRole> projects = content.roles().stream().filter(r -> "project".equals(r.kind())).toList();
        if (!jobs.isEmpty()) {
            h.append("<h2>Experience</h2>");
            jobs.forEach(r -> role(h, r));
        }
        if (!projects.isEmpty()) {
            h.append("<h2>Projects</h2>");
            projects.forEach(r -> role(h, r));
        }
        if (!content.skillGroupsOrEmpty().isEmpty()) {
            // One line per category, in the user's own order: "• Languages: JavaScript, TypeScript".
            h.append("<h2>Skills</h2><ul class=\"skills\">");
            for (SkillGroup g : content.skillGroupsOrEmpty()) {
                if (g.itemsOrEmpty().isEmpty()) {
                    continue;
                }
                h.append("<li><b>").append(esc(g.category())).append(":</b> ")
                        .append(esc(String.join(", ", g.itemsOrEmpty()))).append("</li>");
            }
            h.append("</ul>");
        } else if (content.skills() != null && !content.skills().isEmpty()) {
            h.append("<h2>Skills</h2><p class=\"skills\">").append(esc(String.join(", ", content.skills()))).append("</p>");
        }
        if (profile.education() != null && !profile.education().isEmpty()) {
            h.append("<h2>Education</h2>");
            for (Profile.Education e : profile.education()) {
                h.append("<div class=\"edu\"><table class=\"head\"><tr><td><span class=\"company\">").append(esc(e.school()))
                        .append("</span>");
                if (e.degree() != null && !e.degree().isBlank()) {
                    h.append(" <span class=\"meta\">- ").append(esc(e.degree())).append("</span>");
                }
                h.append("</td><td class=\"right meta\">").append(esc(range(e.start(), e.end(), true))).append("</td></tr></table>");
                if (e.detail() != null && !e.detail().isBlank()) {
                    h.append("<div class=\"meta\">").append(esc(e.detail())).append("</div>");
                }
                h.append("</div>");
            }
        }
        h.append("</div></body></html>");
        return h.toString();
    }

    private static void role(StringBuilder h, ResumeContent.ResumeRole r) {
        boolean project = "project".equals(r.kind());
        h.append("<div class=\"role\"><table class=\"head\"><tr><td><span class=\"company\">")
                .append(esc(project ? r.title() : r.company())).append("</span>");
        if (!project) {
            h.append(" <span class=\"meta\">- </span><span class=\"title\">").append(esc(r.title())).append("</span>");
        } else if (r.company() != null && !r.company().isBlank() && !r.company().equals(r.title())) {
            h.append(" <span class=\"meta\">- ").append(esc(r.company())).append("</span>");
        }
        h.append("</td><td class=\"right meta\">");
        String dates = range(r.start(), r.end(), false);
        String where = r.location() == null || r.location().isBlank() ? "" : r.location().strip();
        // An undated role (often a project) prints just its location, with no dangling separator.
        h.append(esc(where.isEmpty() || dates.isEmpty() ? where + dates : where + "  ·  " + dates)).append("</td></tr></table>");
        if (!r.bullets().isEmpty()) {
            h.append("<ul>");
            for (Bullet b : r.bullets()) {
                h.append("<li>").append(esc(b.text())).append("</li>");
            }
            h.append("</ul>");
        }
        h.append("</div>");
    }

    private static String range(String start, String end, boolean raw) {
        if (start == null && end == null) {
            return "";
        }
        String s = start == null ? "" : raw ? display(start) : Dates.display(start);
        String e = raw ? (end == null ? "" : display(end)) : Dates.display(end);
        return s.isEmpty() ? e : s + " - " + e;
    }

    private static String display(String value) {
        if (value.strip().matches("\\d{4}")) {
            return value.strip(); // a bare year stays a year
        }
        String normalized = Dates.normalize(value);
        return normalized == null ? value : Dates.display(normalized);
    }

    private static void add(List<String> list, String value) {
        if (value != null && !value.isBlank()) {
            list.add(value.trim());
        }
    }

    /** XML-escapes and maps characters the built-in PDF fonts can't draw. */
    public static String esc(String value) {
        if (value == null) {
            return "";
        }
        CharsetEncoder winAnsi = Charset.forName("windows-1252").newEncoder();
        StringBuilder sb = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                default -> {
                    if (REPLACE.containsKey(c)) {
                        sb.append(REPLACE.get(c));
                    } else if (c == '\n' || c == '\t') {
                        sb.append(' ');
                    } else if (c >= 0x20 && winAnsi.canEncode(c)) {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }
}
