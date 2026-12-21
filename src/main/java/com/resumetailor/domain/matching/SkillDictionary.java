package com.resumetailor.domain.matching;

import com.resumetailor.domain.model.Skill;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Loads resources/skills/aliases.json once; builds a per-user catalog with the user's own aliases. */
@Component
public class SkillDictionary {

    private final Map<String, SkillCatalog.Entry> global = new LinkedHashMap<>();
    private final SkillCatalog base;

    public SkillDictionary(JsonMapper json) {
        try (InputStream in = SkillDictionary.class.getResourceAsStream("/skills/aliases.json")) {
            JsonNode root = json.readTree(in);
            for (var entry : root.properties()) {
                List<String> aliases = new ArrayList<>();
                entry.getValue().path("aliases").forEach(a -> aliases.add(a.asString()));
                global.put(entry.getKey(), new SkillCatalog.Entry(entry.getKey(),
                        entry.getValue().path("name").asString(entry.getKey()), aliases));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        this.base = new SkillCatalog(global, List.of());
    }

    public SkillCatalog catalog(Collection<Skill> userSkills) {
        return userSkills == null || userSkills.isEmpty() ? base : new SkillCatalog(global, userSkills);
    }

    public SkillCatalog base() {
        return base;
    }
}
