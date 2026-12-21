package com.resumetailor.domain.model;

import java.time.Instant;

/**
 * One signed-in device. The refresh token is "{sessionId}.{secret}"; only SHA-256 hashes of
 * secrets are stored. previousHash lets a just-rotated token fail softly (two tabs refreshing).
 * expiresAt is epoch seconds (DynamoDB TTL).
 */
public record Session(String sessionId, String userId, String email, String currentHash, String previousHash,
                      Instant rotatedAt, Instant createdAt, long expiresAt) {
}
