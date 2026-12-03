package com.northwind.investigator.security;

import com.northwind.investigator.security.audit.SecurityAuditService;
import com.northwind.investigator.security.audit.SecurityEventType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Handles missing or invalid credentials: HTTP 401 with a Basic challenge, a problem
 * body, and a security event. Only the attempted username is recorded, never the password.
 */
@Component
public class AuditingAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private final SecurityAuditService audit;
    private final ProblemResponseWriter writer;

    public AuditingAuthenticationEntryPoint(SecurityAuditService audit, ProblemResponseWriter writer) {
        this.audit = audit;
        this.writer = writer;
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
                         AuthenticationException authException) throws IOException {
        String attemptedUser = attemptedUsername(request);
        audit.record(SecurityEventType.AUTHENTICATION_FAILED, attemptedUser, request.getMethod(),
                request.getRequestURI(), attemptedUser == null ? "No credentials supplied" : "Invalid credentials");
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"investigator\"");
        writer.write(request, response, HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED",
                "Valid credentials are required.");
    }

    /** Extracts only the username part of a Basic Authorization header. */
    static String attemptedUsername(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.regionMatches(true, 0, "Basic ", 0, 6)) {
            return null;
        }
        try {
            String decoded = new String(Base64.getDecoder().decode(header.substring(6).trim()), StandardCharsets.UTF_8);
            int colon = decoded.indexOf(':');
            String username = colon >= 0 ? decoded.substring(0, colon) : decoded;
            return username.isBlank() ? null : username;
        } catch (IllegalArgumentException e) {
            return "<malformed>";
        }
    }
}
