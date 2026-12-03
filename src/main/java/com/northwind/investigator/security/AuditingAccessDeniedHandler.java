package com.northwind.investigator.security;

import com.northwind.investigator.security.audit.SecurityAuditService;
import com.northwind.investigator.security.audit.SecurityEventType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * Handles explicit access to a resource outside the caller's role: HTTP 403, a problem
 * body, and a security event. Covers both URL rules and denials raised by services.
 */
@Component
public class AuditingAccessDeniedHandler implements AccessDeniedHandler {

    private final SecurityAuditService audit;
    private final ProblemResponseWriter writer;

    public AuditingAccessDeniedHandler(SecurityAuditService audit, ProblemResponseWriter writer) {
        this.audit = audit;
        this.writer = writer;
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response,
                       AccessDeniedException exception) throws IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        audit.record(SecurityEventType.ACCESS_DENIED, auth == null ? null : auth.getName(),
                request.getMethod(), request.getRequestURI(), exception.getMessage());
        writer.write(request, response, HttpStatus.FORBIDDEN, "ACCESS_DENIED",
                "You do not have permission to access this resource.");
    }
}
