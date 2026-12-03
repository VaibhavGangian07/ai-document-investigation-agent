package com.northwind.investigator.security;

import com.northwind.investigator.document.Classification;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AccessModelTest {

    private final CurrentCaller caller = new CurrentCaller();

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void employeeReadsPublicOnlyAndHrReadsEverything() {
        assertThat(AccessScope.of("e", Role.EMPLOYEE).classifications()).containsExactly(Classification.PUBLIC);
        assertThat(AccessScope.of("h", Role.HR).classifications())
                .containsExactlyInAnyOrder(Classification.PUBLIC, Classification.RESTRICTED);
        assertThat(AccessScope.of("e", Role.EMPLOYEE).canRead(Classification.RESTRICTED)).isFalse();
    }

    @Test
    void accessScopeIsResolvedFromAuthenticatedCaller() {
        authenticate("hr", "ROLE_HR");
        AccessScope scope = caller.accessScope();
        assertThat(scope.username()).isEqualTo("hr");
        assertThat(scope.role()).isEqualTo(Role.HR);
    }

    @Test
    void callerWithoutApplicationRoleIsRejected() {
        authenticate("someone", "ROLE_OTHER");
        assertThatThrownBy(caller::accessScope).isInstanceOf(InsufficientAuthenticationException.class);
    }

    @Test
    void unauthenticatedCallerIsRejected() {
        assertThatThrownBy(caller::accessScope).isInstanceOf(InsufficientAuthenticationException.class);
    }

    @Test
    void attemptedUsernameIsExtractedWithoutPassword() {
        assertThat(AuditingAuthenticationEntryPoint.attemptedUsername(basic("alice:secret"))).isEqualTo("alice");
        assertThat(AuditingAuthenticationEntryPoint.attemptedUsername(new MockHttpServletRequest())).isNull();
        MockHttpServletRequest malformed = new MockHttpServletRequest();
        malformed.addHeader("Authorization", "Basic !!!not-base64");
        assertThat(AuditingAuthenticationEntryPoint.attemptedUsername(malformed)).isEqualTo("<malformed>");
    }

    private static MockHttpServletRequest basic(String credentials) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Basic "
                + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8)));
        return request;
    }

    private static void authenticate(String user, String authority) {
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                user, null, List.of(new SimpleGrantedAuthority(authority))));
    }
}
