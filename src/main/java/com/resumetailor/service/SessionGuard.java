package com.resumetailor.service;

import com.resumetailor.domain.model.Session;
import com.resumetailor.repository.Store;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Checks that an access token's session still exists. Positive results are cached for 30 s per
 * Lambda instance, so sign-out takes effect within half a minute and most requests skip the read.
 */
@Component
public class SessionGuard {

    private static final Duration CACHE_FOR = Duration.ofSeconds(30);

    private final Store store;
    private final Clock clock;
    private final Map<String, Instant> active = new ConcurrentHashMap<>();

    public SessionGuard(Store store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    public boolean isActive(String sessionId, String userId) {
        Instant now = clock.instant();
        Instant until = active.get(sessionId);
        if (until != null && until.isAfter(now)) {
            return true;
        }
        boolean ok = store.sessions.get(sessionId)
                .filter(s -> s.userId().equals(userId) && s.expiresAt() > now.getEpochSecond())
                .isPresent();
        if (ok) {
            if (active.size() > 10_000) {
                active.clear();
            }
            active.put(sessionId, now.plus(CACHE_FOR));
        } else {
            active.remove(sessionId);
        }
        return ok;
    }

    public void forget(String sessionId) {
        active.remove(sessionId);
    }

    public static boolean expired(Session session, Instant now) {
        return session.expiresAt() <= now.getEpochSecond();
    }
}
