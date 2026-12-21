package com.resumetailor.domain.model;

import java.time.Instant;
import java.util.List;

/** Status is derived (proven needs a confirmed fact); only notUsed is stored. */
public record Skill(String userId, String slug, String name, List<String> aliases, boolean notUsed, Instant updatedAt) {
}
