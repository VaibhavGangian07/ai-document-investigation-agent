package com.northwind.investigator.security.audit;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * Security audit log for reviewers. HR only (enforced in the security configuration).
 */
@Validated
@RestController
@RequestMapping("/api/security-events")
public class SecurityEventController {

    private final SecurityAuditService audit;

    public SecurityEventController(SecurityAuditService audit) {
        this.audit = audit;
    }

    @GetMapping
    public List<SecurityEventView> latest(@RequestParam(defaultValue = "50") @Min(1) @Max(500) int limit) {
        return audit.latest(limit).stream()
                .map(e -> new SecurityEventView(e.getId(), e.getType(), e.getUsername(), e.getHttpMethod(),
                        e.getPath(), e.getDetail(), e.getOccurredAt()))
                .toList();
    }

    public record SecurityEventView(Long id, SecurityEventType type, String username, String httpMethod,
                                    String path, String detail, Instant occurredAt) {
    }
}
