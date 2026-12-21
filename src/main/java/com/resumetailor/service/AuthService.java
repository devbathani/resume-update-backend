package com.resumetailor.service;

import com.resumetailor.config.AppProperties;
import com.resumetailor.domain.model.Profile;
import com.resumetailor.domain.model.Session;
import com.resumetailor.domain.model.User;
import com.resumetailor.repository.DynamoTable;
import com.resumetailor.repository.Store;
import com.resumetailor.util.Ids;
import com.resumetailor.web.auth.JwtService;
import com.resumetailor.web.error.ApiException;
import com.resumetailor.web.error.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import static com.resumetailor.repository.DynamoTable.s;

/**
 * Email + password accounts. Access token: JWT, 30 days. Refresh token: "{sessionId}.{secret}",
 * 90 days sliding, rotated on every use; a reused old token ends the session.
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");
    private static final int MIN_PASSWORD = 8;
    private static final Duration ROTATION_GRACE = Duration.ofSeconds(60);

    public record Tokens(String accessToken, Instant accessTokenExpiresAt, String refreshToken,
                         Instant refreshTokenExpiresAt, Account user) {
    }

    public record Account(String userId, String email, String name) {
    }

    private final Store store;
    private final JwtService jwt;
    private final PasswordEncoder passwords;
    private final SessionGuard guard;
    private final AppProperties.Auth auth;
    private final Clock clock;
    private final String dummyHash;

    public AuthService(Store store, JwtService jwt, PasswordEncoder passwords, SessionGuard guard,
                       AppProperties props, Clock clock) {
        this.store = store;
        this.jwt = jwt;
        this.passwords = passwords;
        this.guard = guard;
        this.auth = props.auth();
        this.clock = clock;
        // Compared against when the email is unknown, so timing doesn't reveal which emails exist.
        this.dummyHash = passwords.encode(Ids.randomToken(16));
    }

    public static String normalizeEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    public Tokens signup(String rawEmail, String password, String rawName) {
        String email = normalizeEmail(rawEmail);
        if (!EMAIL.matcher(email).matches()) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Bad email", "Enter a valid email address.");
        }
        if (password == null || password.length() < MIN_PASSWORD) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Short password",
                    "Use a password of at least " + MIN_PASSWORD + " characters.");
        }
        List<String> allowed = auth.signupAllowedEmails() == null ? List.of() : auth.signupAllowedEmails().stream()
                .map(AuthService::normalizeEmail).filter(e -> !e.isEmpty()).toList();
        if (!allowed.isEmpty() && !allowed.contains(email)) {
            throw new ApiException(ErrorCode.SIGNUP_CLOSED);
        }
        String name = rawName == null || rawName.isBlank() ? null : rawName.trim();
        Instant now = clock.instant();
        User user = new User(email, Ids.ulid(), name, passwords.encode(password), now);
        if (!store.users.putIfAbsent(user)) {
            throw new ApiException(ErrorCode.EMAIL_TAKEN);
        }
        // Prefill the profile so the redactor knows the name and email from the start.
        store.profiles.putIfAbsent(new Profile(user.userId(), name, email, null, null, List.of(), List.of(),
                List.of(), now, null, List.of()));
        log.info("Account created: userId={}", user.userId());
        return startSession(user);
    }

    public Tokens login(String rawEmail, String password) {
        String email = normalizeEmail(rawEmail);
        User user = store.users.get(email).orElse(null);
        if (user == null) {
            passwords.matches(password == null ? "" : password, dummyHash);
            throw new ApiException(ErrorCode.INVALID_CREDENTIALS);
        }
        if (password == null || !passwords.matches(password, user.passwordHash())) {
            throw new ApiException(ErrorCode.INVALID_CREDENTIALS);
        }
        return startSession(user);
    }

    public Tokens refresh(String refreshToken) {
        String[] parts = refreshToken == null ? new String[0] : refreshToken.split("\\.", 2);
        if (parts.length != 2 || parts[0].isBlank() || parts[1].isBlank()) {
            throw new ApiException(ErrorCode.INVALID_REFRESH_TOKEN);
        }
        Instant now = clock.instant();
        Session session = store.sessions.get(parts[0]).orElseThrow(() -> new ApiException(ErrorCode.INVALID_REFRESH_TOKEN));
        if (SessionGuard.expired(session, now)) {
            throw new ApiException(ErrorCode.INVALID_REFRESH_TOKEN);
        }
        String hash = Ids.sha256(parts[1]);
        if (!hash.equals(session.currentHash())) {
            boolean justRotated = hash.equals(session.previousHash()) && session.rotatedAt() != null
                    && session.rotatedAt().plus(ROTATION_GRACE).isAfter(now);
            if (justRotated) {
                throw new ApiException(ErrorCode.REFRESH_TOKEN_ROTATED);
            }
            // An old token came back after the grace period: treat it as stolen and end the session.
            store.sessions.delete(session.sessionId(), null);
            guard.forget(session.sessionId());
            log.warn("Refresh token reuse: sessionId={} userId={}", session.sessionId(), session.userId());
            throw new ApiException(ErrorCode.INVALID_REFRESH_TOKEN);
        }
        String secret = Ids.randomToken(32);
        Instant expiresAt = now.plus(auth.refreshTokenTtl());
        Session rotated = new Session(session.sessionId(), session.userId(), session.email(), Ids.sha256(secret),
                session.currentHash(), now, session.createdAt(), expiresAt.getEpochSecond());
        boolean written = store.sessions.put(rotated, new DynamoTable.Condition("currentHash = :h", Map.of(),
                Map.of(":h", s(session.currentHash()))));
        if (!written) {
            throw new ApiException(ErrorCode.REFRESH_TOKEN_ROTATED);
        }
        User user = store.users.get(session.email()).orElseThrow(() -> new ApiException(ErrorCode.INVALID_REFRESH_TOKEN));
        JwtService.Issued access = jwt.issue(user.userId(), user.email(), session.sessionId());
        return new Tokens(access.token(), access.expiresAt(), session.sessionId() + "." + secret, expiresAt,
                account(user));
    }

    public void logout(String sessionId) {
        store.sessions.delete(sessionId, null);
        guard.forget(sessionId);
    }

    public Account account(String email) {
        return store.users.get(email).map(AuthService::account)
                .orElseThrow(() -> new ApiException(ErrorCode.UNAUTHORIZED, "User missing"));
    }

    private Tokens startSession(User user) {
        Instant now = clock.instant();
        String sessionId = Ids.ulid();
        String secret = Ids.randomToken(32);
        Instant expiresAt = now.plus(auth.refreshTokenTtl());
        store.sessions.put(new Session(sessionId, user.userId(), user.email(), Ids.sha256(secret), null, null, now,
                expiresAt.getEpochSecond()));
        JwtService.Issued access = jwt.issue(user.userId(), user.email(), sessionId);
        return new Tokens(access.token(), access.expiresAt(), sessionId + "." + secret, expiresAt, account(user));
    }

    private static Account account(User user) {
        return new Account(user.userId(), user.email(), user.name());
    }
}
