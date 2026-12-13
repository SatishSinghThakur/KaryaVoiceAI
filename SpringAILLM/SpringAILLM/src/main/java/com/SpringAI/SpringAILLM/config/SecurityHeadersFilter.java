package com.SpringAI.SpringAILLM.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Adds defensive HTTP security headers and enforces max payload bounds
 * on gateway mutation endpoints.
 */
@Component
public class SecurityHeadersFilter extends OncePerRequestFilter {

    private static final long MAX_API_BYTES = 15_000_000L;

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader(
                "Content-Security-Policy",
                "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; "
                        + "img-src 'self' data:; connect-src 'self' wss://generativelanguage.googleapis.com; "
                        + "media-src 'self' blob:; object-src 'none'; frame-ancestors 'none'"
        );

        if (request.getRequestURI().startsWith("/api/")) {
            response.setHeader("Cache-Control", "no-store");
            if (!"GET".equalsIgnoreCase(request.getMethod()) && request.getContentLengthLong() > MAX_API_BYTES) {
                response.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
                response.setContentType("application/json");
                response.getWriter().write("{\"error\":\"Payload exceeds 15MB gateway limit.\"}");
                return;
            }
        }
        filterChain.doFilter(request, response);
    }
}
