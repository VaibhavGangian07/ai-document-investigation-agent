package com.northwind.investigator.security;

import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * Resolves the authenticated caller's {@link AccessScope} from the security context.
 */
@Component
public class CurrentCaller {

    public AccessScope accessScope() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            throw new InsufficientAuthenticationException("No authenticated caller");
        }
        Role role = auth.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .map(CurrentCaller::toRole)
                .filter(r -> r != null)
                // If a user ever had several roles, the least privileged one wins.
                .min((a, b) -> Integer.compare(a.readableClassifications().size(), b.readableClassifications().size()))
                .orElseThrow(() -> new InsufficientAuthenticationException("Caller has no application role"));
        return AccessScope.of(auth.getName(), role);
    }

    private static Role toRole(String authority) {
        for (Role role : Role.values()) {
            if (role.authority().equals(authority)) {
                return role;
            }
        }
        return null;
    }
}
