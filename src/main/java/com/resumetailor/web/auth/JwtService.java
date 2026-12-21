package com.resumetailor.web.auth;

import com.resumetailor.config.AppProperties;
import com.resumetailor.integration.SecretProvider;
import com.resumetailor.web.error.ApiException;
import com.resumetailor.web.error.ErrorCode;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

/** HS256 access tokens (30 days by default) signed with jwt-secret (at least 32 bytes). */
@Service
public class JwtService {

    public record Issued(String token, Instant expiresAt) {
    }

    private final SecretProvider secrets;
    private final AppProperties.Auth auth;
    private final Clock clock;

    public JwtService(SecretProvider secrets, AppProperties props, Clock clock) {
        this.secrets = secrets;
        this.auth = props.auth();
        this.clock = clock;
    }

    public Issued issue(String userId, String email, String sessionId) {
        Instant now = clock.instant();
        Instant expiresAt = now.plus(auth.accessTokenTtl());
        String token = Jwts.builder()
                .issuer(auth.issuer())
                .subject(userId)
                .claim("email", email)
                .claim("sid", sessionId)
                .id(UUID.randomUUID().toString())
                .issuedAt(Date.from(now))
                .expiration(Date.from(expiresAt))
                .signWith(key(), Jwts.SIG.HS256)
                .compact();
        return new Issued(token, expiresAt);
    }

    public Principal verify(String token) {
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(key())
                    .requireIssuer(auth.issuer())
                    .clock(() -> Date.from(clock.instant()))
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
            String subject = claims.getSubject();
            String sid = claims.get("sid", String.class);
            if (subject == null || subject.isBlank() || sid == null || sid.isBlank()) {
                throw new ApiException(ErrorCode.UNAUTHORIZED, "Token has no subject or session");
            }
            return new Principal(subject, claims.get("email", String.class), sid);
        } catch (ExpiredJwtException e) {
            throw new ApiException(ErrorCode.TOKEN_EXPIRED);
        } catch (JwtException | IllegalArgumentException e) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, "Invalid token: " + e.getClass().getSimpleName());
        }
    }

    private SecretKey key() {
        byte[] bytes = secrets.get(SecretProvider.JWT_SECRET).getBytes(StandardCharsets.UTF_8);
        if (bytes.length < 32) {
            throw new ApiException(ErrorCode.CONFIGURATION_ERROR, "jwt-secret must be at least 32 bytes");
        }
        return Keys.hmacShaKeyFor(bytes);
    }
}
