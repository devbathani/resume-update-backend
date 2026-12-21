package com.resumetailor.domain.model;

import java.time.Instant;

/** Keyed by normalized email. passwordHash is bcrypt. */
public record User(String email, String userId, String name, String passwordHash, Instant createdAt) {
}
