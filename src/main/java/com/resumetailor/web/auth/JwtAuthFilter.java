package com.resumetailor.web.auth;

import com.resumetailor.service.SessionGuard;
import com.resumetailor.web.dto.ApiResponse;
import com.resumetailor.web.error.ApiException;
import com.resumetailor.web.error.ErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Requires a valid Bearer token on every /api route except the public ones, and that its session
 * still exists (so sign-out revokes a 30-day access token).
 */
public class JwtAuthFilter extends OncePerRequestFilter {

    private static final Set<String> PUBLIC_PATHS = Set.of(
            "/api/health", "/api/auth/signup", "/api/auth/login", "/api/auth/refresh");
    /** Local file storage: authorized by a signed token in the path instead. */
    private static final String FILES_PREFIX = "/api/files/";
    private static final Pattern BEARER = Pattern.compile("^Bearer\\s+(\\S+)$", Pattern.CASE_INSENSITIVE);

    private final JwtService jwt;
    private final SessionGuard sessions;
    private final JsonMapper json;

    public JwtAuthFilter(JwtService jwt, SessionGuard sessions, JsonMapper json) {
        this.jwt = jwt;
        this.sessions = sessions;
        this.json = json;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return "OPTIONS".equalsIgnoreCase(request.getMethod())
                || !path.startsWith("/api/")
                || PUBLIC_PATHS.contains(path)
                || path.startsWith(FILES_PREFIX);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        Matcher matcher = header == null ? null : BEARER.matcher(header.trim());
        if (matcher == null || !matcher.matches()) {
            reject(response, ErrorCode.UNAUTHORIZED);
            return;
        }
        try {
            Principal principal = jwt.verify(matcher.group(1));
            if (!sessions.isActive(principal.sessionId(), principal.userId())) {
                throw new ApiException(ErrorCode.INVALID_REFRESH_TOKEN, "Session revoked");
            }
            request.setAttribute(Principal.ATTRIBUTE, principal);
        } catch (ApiException e) {
            reject(response, e.code());
            return;
        }
        chain.doFilter(request, response);
    }

    private void reject(HttpServletResponse response, ErrorCode code) throws IOException {
        response.setStatus(code.status().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        json.writeValue(response.getOutputStream(), ApiResponse.failure(code, code.defaultMessage()));
    }
}
