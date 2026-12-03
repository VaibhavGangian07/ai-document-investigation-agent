package com.northwind.investigator.security.audit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

/**
 * Records security events in their own transaction, independent of the caller's.
 * A failure to persist an event is logged but never changes the security decision
 * itself (the request is still rejected).
 */
@Service
public class SecurityAuditService {

    private static final Logger log = LoggerFactory.getLogger(SecurityAuditService.class);

    private final SecurityEventRepository repository;
    private final TransactionTemplate newTransaction;
    private final Clock clock;

    public SecurityAuditService(SecurityEventRepository repository, PlatformTransactionManager txManager, Clock clock) {
        this.repository = repository;
        this.newTransaction = new TransactionTemplate(txManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
    }

    public void record(SecurityEventType type, String username, String httpMethod, String path, String detail) {
        log.warn("Security event {}: user={} {} {} - {}", type, username, httpMethod, path, detail);
        try {
            newTransaction.executeWithoutResult(status -> repository.save(
                    new SecurityEvent(type, username, httpMethod, path, detail, Instant.now(clock))));
        } catch (RuntimeException e) {
            log.error("Failed to persist security event {} for user={} {} {}", type, username, httpMethod, path, e);
        }
    }

    @Transactional(readOnly = true)
    public List<SecurityEvent> latest(int limit) {
        return repository.findAllByOrderByOccurredAtDescIdDesc(PageRequest.of(0, limit));
    }
}
