package com.resumetailor.service;

import com.resumetailor.domain.matching.SkillCatalog;
import com.resumetailor.domain.matching.SkillDictionary;
import com.resumetailor.domain.model.Fact;
import com.resumetailor.domain.model.Profile;
import com.resumetailor.domain.model.Role;
import com.resumetailor.domain.model.Skill;
import com.resumetailor.domain.model.SkillGroup;
import com.resumetailor.domain.model.WorkStory;
import com.resumetailor.domain.resume.Dates;
import com.resumetailor.repository.Store;
import com.resumetailor.util.Ids;
import com.resumetailor.web.error.ApiException;
import com.resumetailor.web.error.ErrorCode;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Profile, roles, facts and skills: the proof bank (TECHNICAL_PLAN.md §4, stage 1). */
@Service
public class ProofBankService {

    /** Everything for one user, loaded once per request or run. Roles are newest first. */
    public record Snapshot(Profile profile, List<Role> roles, List<Fact> facts, List<Skill> skills, SkillCatalog catalog) {

        public Map<String, Fact> factsById() {
            Map<String, Fact> map = new LinkedHashMap<>();
            facts.forEach(f -> map.put(f.factId(), f));
            return map;
        }

        public Set<String> notUsed() {
            Set<String> set = new HashSet<>();
            skills.stream().filter(Skill::notUsed).forEach(s -> set.add(s.slug()));
            return set;
        }

        /** Skills shown by any fact. Every fact counts: there is no separate confirm step any more. */
        public Set<String> proven() {
            Set<String> set = new HashSet<>();
            facts.forEach(f -> set.addAll(f.skillsOrEmpty()));
            return set;
        }
    }

    public record SkillView(String slug, String name, String status, List<String> aliases, int factCount) {
    }

    public record RoleInput(String company, String title, String kind, String location, String start, String end,
                            Integer bulletLimit, Integer sortOrder) {
    }

    public record FactInput(String roleId, String text, List<String> skills, String metric, WorkStory story,
                            Boolean confirmed) {
    }

    private final Store store;
    private final SkillDictionary dictionary;
    private final Clock clock;

    public ProofBankService(Store store, SkillDictionary dictionary, Clock clock) {
        this.store = store;
        this.dictionary = dictionary;
        this.clock = clock;
    }

    public Snapshot snapshot(String userId) {
        List<Skill> skills = store.skills.query(userId, false);
        List<Role> roles = new ArrayList<>(store.roles.query(userId, false));
        roles.sort(ROLE_ORDER);
        return new Snapshot(profile(userId), roles, store.facts.query(userId, false), skills, dictionary.catalog(skills));
    }

    /** Current roles first, then by end date, then start date, newest first; sortOrder breaks ties. */
    public static final Comparator<Role> ROLE_ORDER = Comparator
            .comparing((Role r) -> r.isProject() ? 1 : 0)
            .thenComparing((Role r) -> r.end() == null ? "9999-99" : r.end(), Comparator.reverseOrder())
            .thenComparing((Role r) -> r.start() == null ? "0000-00" : r.start(), Comparator.reverseOrder())
            .thenComparingInt(Role::sortOrder);

    // ---- profile

    public Profile profile(String userId) {
        return store.profiles.get(userId).orElse(Profile.empty(userId));
    }

    /** education, summary and skillGroups are kept when the input leaves them out (null). */
    public Profile saveProfile(String userId, Profile input) {
        Profile old = profile(userId);
        Profile p = new Profile(userId, trim(input.name()), trim(input.email()), trim(input.phone()),
                trim(input.location()), clean(input.links()), input.education() == null ? old.education() : input.education(),
                clean(input.neverSend()), clock.instant(),
                input.summary() != null ? trim(input.summary()) : old.summary(),
                input.skillGroups() != null ? cleanGroups(input.skillGroups()) : old.skillGroupsOrEmpty());
        store.profiles.put(p);
        return p;
    }

    // ---- roles

    public Role createRole(String userId, RoleInput in) {
        require(in.company() != null && !in.company().isBlank(), "Company is required.");
        require(in.title() != null && !in.title().isBlank(), "Title is required.");
        Role role = new Role(userId, Ids.ulid(), in.company().trim(), in.title().trim(),
                "project".equals(in.kind()) ? "project" : "job", trim(in.location()), date(in.start(), "start"),
                Dates.isPresent(in.end()) ? null : date(in.end(), "end"), limit(in.bulletLimit(), in.kind()),
                in.sortOrder() == null ? 0 : in.sortOrder(), clock.instant());
        requireOrder(role.start(), role.end());
        store.roles.put(role);
        return role;
    }

    public Role updateRole(String userId, String roleId, RoleInput in) {
        Role r = role(userId, roleId);
        Role updated = new Role(userId, roleId,
                in.company() != null ? in.company().trim() : r.company(),
                in.title() != null ? in.title().trim() : r.title(),
                in.kind() != null ? ("project".equals(in.kind()) ? "project" : "job") : r.kind(),
                in.location() != null ? trim(in.location()) : r.location(),
                in.start() != null ? date(in.start(), "start") : r.start(),
                in.end() != null ? (Dates.isPresent(in.end()) ? null : date(in.end(), "end")) : r.end(),
                in.bulletLimit() != null ? limit(in.bulletLimit(), r.kind()) : r.bulletLimit(),
                in.sortOrder() != null ? in.sortOrder() : r.sortOrder(), r.createdAt());
        requireOrder(updated.start(), updated.end());
        store.roles.put(updated);
        return updated;
    }

    /** "2024-03" or "2024"; an end before the start is refused. Same year with a month missing passes. */
    static void requireOrder(String start, String end) {
        if (start == null || end == null || start.length() < 4 || end.length() < 4) {
            return;
        }
        int ys = Integer.parseInt(start.substring(0, 4)), ye = Integer.parseInt(end.substring(0, 4));
        boolean months = start.length() >= 7 && end.length() >= 7;
        require(ye > ys || (ye == ys && (!months || end.substring(5, 7).compareTo(start.substring(5, 7)) >= 0)),
                "The end date is before the start date.");
    }

    public void deleteRole(String userId, String roleId) {
        role(userId, roleId);
        List<TransactWriteItem> items = new ArrayList<>();
        for (Fact f : store.facts.query(userId, false)) {
            if (roleId.equals(f.roleId())) {
                items.add(store.facts.deleteTx(userId, f.factId()));
            }
        }
        // Delete facts in chunks (transactions take at most 100 items), then the role.
        for (int i = 0; i < items.size(); i += 90) {
            store.transact(items.subList(i, Math.min(items.size(), i + 90)));
        }
        store.roles.delete(userId, roleId);
    }

    public Role role(String userId, String roleId) {
        return store.roles.get(userId, roleId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "Role"));
    }

    // ---- facts

    public Fact createFact(String userId, FactInput in, String source) {
        require(in.roleId() != null, "Pick a role for this fact.");
        role(userId, in.roleId());
        require(in.text() != null && in.text().trim().length() >= 3, "Write the fact.");
        Instant now = clock.instant();
        SkillCatalog catalog = snapshotCatalog(userId);
        Fact fact = new Fact(userId, Ids.ulid(), in.roleId(), in.text().trim(), skills(catalog, in.skills(), in.text()),
                trim(in.metric()), source, in.confirmed() == null || in.confirmed(), in.story(), now, now);
        store.facts.put(fact);
        return fact;
    }

    public Fact updateFact(String userId, String factId, FactInput in) {
        Fact f = fact(userId, factId);
        if (in.roleId() != null) {
            role(userId, in.roleId());
        }
        String text = in.text() != null ? in.text().trim() : f.text();
        require(text.length() >= 3, "Write the fact.");
        List<String> skills = in.skills() != null ? skills(snapshotCatalog(userId), in.skills(), text) : f.skills();
        Fact updated = new Fact(userId, factId, in.roleId() != null ? in.roleId() : f.roleId(), text, skills,
                in.metric() != null ? trim(in.metric()) : f.metric(), f.source(),
                in.confirmed() != null ? in.confirmed() : f.confirmed(),
                in.story() != null ? (in.story().isEmpty() ? null : in.story()) : f.story(), f.createdAt(), clock.instant());
        store.facts.put(updated);
        return updated;
    }

    public int confirmFacts(String userId, List<String> factIds) {
        Instant now = clock.instant();
        int count = 0;
        for (String id : factIds) {
            Fact f = store.facts.get(userId, id).orElse(null);
            if (f != null && !f.confirmed()) {
                store.facts.put(new Fact(userId, id, f.roleId(), f.text(), f.skills(), f.metric(), f.source(), true,
                        f.story(), f.createdAt(), now));
                count++;
            }
        }
        return count;
    }

    public void deleteFact(String userId, String factId) {
        fact(userId, factId);
        store.facts.delete(userId, factId);
    }

    public Fact fact(String userId, String factId) {
        return store.facts.get(userId, factId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "Fact"));
    }

    // ---- skills

    public List<SkillView> skills(String userId) {
        Snapshot s = snapshot(userId);
        Map<String, int[]> counts = new LinkedHashMap<>();
        for (Fact f : s.facts()) {
            for (String slug : f.skillsOrEmpty()) {
                int[] c = counts.computeIfAbsent(slug, k -> new int[2]);
                c[f.confirmed() ? 0 : 1]++;
            }
        }
        Map<String, Skill> rows = new LinkedHashMap<>();
        s.skills().forEach(k -> rows.put(k.slug(), k));
        Set<String> slugs = new java.util.TreeSet<>(counts.keySet());
        slugs.addAll(rows.keySet());
        List<SkillView> out = new ArrayList<>();
        for (String slug : slugs) {
            int[] c = counts.getOrDefault(slug, new int[2]);
            Skill row = rows.get(slug);
            String status = c[0] > 0 ? "proven" : row != null && row.notUsed() ? "not_used" : "unknown";
            out.add(new SkillView(slug, row != null && row.name() != null ? row.name() : s.catalog().nameOf(slug), status,
                    row != null && row.aliases() != null ? row.aliases() : List.of(), c[0]));
        }
        return out;
    }

    public Skill updateSkill(String userId, String slugOrName, Boolean notUsed, List<String> aliases, String name) {
        SkillCatalog catalog = snapshotCatalog(userId);
        String slug = catalog.slugOf(slugOrName);
        require(slug != null, "Unknown skill.");
        Skill existing = store.skills.get(userId, slug).orElse(null);
        Skill updated = new Skill(userId, slug,
                name != null ? name.trim() : existing != null && existing.name() != null ? existing.name() : catalog.nameOf(slug),
                aliases != null ? clean(aliases) : existing != null ? existing.aliases() : List.of(),
                notUsed != null ? notUsed : existing != null && existing.notUsed(), clock.instant());
        store.skills.put(updated);
        return updated;
    }

    // ---- helpers

    private SkillCatalog snapshotCatalog(String userId) {
        return dictionary.catalog(store.skills.query(userId, false));
    }

    public static List<String> skills(SkillCatalog catalog, List<String> names, String scanText) {
        Set<String> out = new java.util.LinkedHashSet<>(catalog.normalize(names));
        if ((names == null || names.isEmpty()) && scanText != null) {
            out.addAll(catalog.scan(scanText));
        }
        return out.stream().limit(16).toList();
    }

    static int limit(Integer requested, String kind) {
        if (requested != null) {
            return Math.max(1, Math.min(8, requested));
        }
        return "project".equals(kind) ? 2 : 3;
    }

    private static String date(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String d = Dates.normalize(raw);
        if (d == null) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Bad date", "Use a " + field + " date like 2023-04 or Apr 2023.");
        }
        return d;
    }

    private static void require(boolean ok, String message) {
        if (!ok) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, message, message);
        }
    }

    static String trim(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    public static List<SkillGroup> cleanGroups(List<SkillGroup> groups) {
        List<SkillGroup> out = new ArrayList<>();
        Set<String> categories = new HashSet<>();
        for (SkillGroup g : groups) {
            String category = trim(g.category());
            List<String> items = clean(g.itemsOrEmpty());
            if (category != null && !items.isEmpty() && categories.add(category.toLowerCase(java.util.Locale.ROOT))) {
                out.add(new SkillGroup(category, items, null));
            }
        }
        return out.stream().limit(12).toList();
    }

    static List<String> clean(List<String> list) {
        if (list == null) {
            return List.of();
        }
        return list.stream().filter(s -> s != null && !s.isBlank()).map(String::trim).distinct().limit(50).toList();
    }
}
