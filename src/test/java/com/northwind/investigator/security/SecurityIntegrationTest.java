package com.northwind.investigator.security;

import com.northwind.investigator.security.audit.SecurityEvent;
import com.northwind.investigator.security.audit.SecurityEventRepository;
import com.northwind.investigator.security.audit.SecurityEventType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class SecurityIntegrationTest {

    private static final RequestPostProcessor EMPLOYEE = httpBasic("employee", "employee-test");
    private static final RequestPostProcessor HR = httpBasic("hr", "hr-test");

    @Autowired MockMvc mvc;
    @Autowired SecurityEventRepository events;

    @BeforeEach
    void clearEvents() {
        events.deleteAll();
    }

    // --- Authentication (401) ---

    @Test
    void healthIsPublic() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }

    @Test
    void missingCredentialsReturn401ProblemWithBasicChallenge() throws Exception {
        mvc.perform(get("/api/documents"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, containsString("Basic")))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"))
                .andExpect(jsonPath("$.status").value(401));

        SecurityEvent event = singleEvent();
        assertThat(event.getType()).isEqualTo(SecurityEventType.AUTHENTICATION_FAILED);
        assertThat(event.getUsername()).isNull();
        assertThat(event.getPath()).isEqualTo("/api/documents");
    }

    @Test
    void wrongPasswordReturns401AndAuditsUsernameButNeverPassword() throws Exception {
        mvc.perform(get("/api/documents").with(httpBasic("employee", "wrong-secret")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));

        SecurityEvent event = singleEvent();
        assertThat(event.getType()).isEqualTo(SecurityEventType.AUTHENTICATION_FAILED);
        assertThat(event.getUsername()).isEqualTo("employee");
        assertThat(event.getDetail()).doesNotContain("wrong-secret");
    }

    @Test
    void unknownUserReturns401() throws Exception {
        mvc.perform(get("/api/documents").with(httpBasic("mallory", "x")))
                .andExpect(status().isUnauthorized());
        assertThat(singleEvent().getUsername()).isEqualTo("mallory");
    }

    // --- Access scope ---

    @Test
    void employeeListsOnlyPublicDocuments() throws Exception {
        mvc.perform(get("/api/documents").with(EMPLOYEE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(8)))
                .andExpect(jsonPath("$[*].classification", everyItem(is("PUBLIC"))))
                .andExpect(jsonPath("$[*].id", not(hasItem("COMP-FRAMEWORK"))));
        assertThat(events.count()).isZero();
    }

    @Test
    void hrListsPublicAndRestrictedDocuments() throws Exception {
        mvc.perform(get("/api/documents").with(HR))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(10)))
                .andExpect(jsonPath("$[*].id", hasItem("COMP-FRAMEWORK")))
                .andExpect(jsonPath("$[*].id", hasItem("PROC-SEPARATION")));
    }

    @Test
    void employeeCanReadPublicDocument() throws Exception {
        mvc.perform(get("/api/documents/HB-V4").with(EMPLOYEE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metadata.id").value("HB-V4"))
                .andExpect(jsonPath("$.metadata.supersedes[0]").value("HB-V3"))
                .andExpect(jsonPath("$.content", containsString("16 weeks")));
    }

    // --- Explicit unauthorized access (403) ---

    @Test
    void employeeRequestingRestrictedDocumentGets403WithoutContentAndIsAudited() throws Exception {
        mvc.perform(get("/api/documents/COMP-FRAMEWORK").with(EMPLOYEE))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"))
                .andExpect(content().string(not(containsString("Salary bands"))));

        SecurityEvent event = singleEvent();
        assertThat(event.getType()).isEqualTo(SecurityEventType.ACCESS_DENIED);
        assertThat(event.getUsername()).isEqualTo("employee");
        assertThat(event.getPath()).isEqualTo("/api/documents/COMP-FRAMEWORK");
    }

    @Test
    void hrCanReadRestrictedDocument() throws Exception {
        mvc.perform(get("/api/documents/COMP-FRAMEWORK").with(HR))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metadata.classification").value("RESTRICTED"))
                .andExpect(jsonPath("$.content", containsString("Salary bands")));
    }

    @Test
    void unknownDocumentIs404ForEveryRole() throws Exception {
        mvc.perform(get("/api/documents/NOPE").with(EMPLOYEE))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mvc.perform(get("/api/documents/NOPE").with(HR))
                .andExpect(status().isNotFound());
    }

    @Test
    void securityEventsAreHrOnly() throws Exception {
        mvc.perform(get("/api/security-events").with(EMPLOYEE))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/security-events").with(HR))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].type").value("ACCESS_DENIED"))
                .andExpect(jsonPath("$[0].username").value("employee"));
    }

    @Test
    void securityEventLimitIsValidated() throws Exception {
        mvc.perform(get("/api/security-events").param("limit", "0").with(HR))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
    }

    @Test
    void evaluationEndpointsDoNotExistOutsideTheEvaluationProfile() throws Exception {
        mvc.perform(post("/api/eval/retrieve").with(HR).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\": \"leave\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void h2ConsoleIsHrOnly() throws Exception {
        mvc.perform(get("/h2-console/").with(EMPLOYEE))
                .andExpect(status().isForbidden());
    }

    private SecurityEvent singleEvent() {
        List<SecurityEvent> all = events.findAll();
        assertThat(all).hasSize(1);
        return all.get(0);
    }
}
