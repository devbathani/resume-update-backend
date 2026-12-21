package com.resumetailor.web.logging;

import com.resumetailor.web.auth.Principal;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * One line per API call: method, path, status, time and user, e.g.
 * {@code GET /api/roles -> 200 (63 ms) user=01MA…}. Never logs bodies, query strings, headers or tokens.
 * Run polling ({@code GET /api/runs/…}, once a second while the AI works) is logged at DEBUG.
 */
public class RequestLogFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RequestLogFilter.class);
    private static final String FILES_PREFIX = "/api/files/";

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return "OPTIONS".equalsIgnoreCase(request.getMethod()) || !request.getRequestURI().startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long start = System.nanoTime();
        try {
            chain.doFilter(request, response);
        } finally {
            long ms = (System.nanoTime() - start) / 1_000_000;
            String method = request.getMethod();
            String path = safePath(request.getRequestURI());
            Object principal = request.getAttribute(Principal.ATTRIBUTE);
            String user = principal instanceof Principal p ? " user=" + p.userId() : "";
            boolean polling = "GET".equals(method) && path.startsWith("/api/runs/");
            if (polling) {
                log.debug("{} {} -> {} ({} ms){}", method, path, response.getStatus(), ms, user);
            } else {
                log.info("{} {} -> {} ({} ms){}", method, path, response.getStatus(), ms, user);
            }
        }
    }

    /** Local file links carry a signed token in the path: keep it out of the log. */
    static String safePath(String path) {
        return path.startsWith(FILES_PREFIX) ? FILES_PREFIX + "…" : path;
    }
}
