package com.northwind.investigator.evaluation;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("evaluation")
class EvaluationRetrievalControllerTest {

    private static final RequestPostProcessor EMPLOYEE = httpBasic("employee", "employee-test");
    private static final RequestPostProcessor HR = httpBasic("hr", "hr-test");

    @Autowired MockMvc mvc;

    @Test
    void hrRetrievesRankedChunksWithOffsetsAndRanks() throws Exception {
        mvc.perform(post("/api/eval/retrieve").with(HR).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"query": "salary band for grade L4", "topK": 3}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.topK").value(3))
                .andExpect(jsonPath("$.chunks[0].rank").value(1))
                .andExpect(jsonPath("$.chunks[0].startOffset").isNumber())
                .andExpect(jsonPath("$.chunks[*].documentId", hasItem("COMP-FRAMEWORK")))
                .andExpect(jsonPath("$.latencyMillis").isNumber());
    }

    @Test
    void hrCanEvaluateWithEmployeeScopeToCheckForLeakage() throws Exception {
        mvc.perform(post("/api/eval/retrieve").with(HR).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"query": "salary band for grade L4", "topK": 10, "asRole": "EMPLOYEE"}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.chunks[*].classification", everyItem(is("PUBLIC"))));
    }

    @Test
    void employeeCannotUseEvaluationEndpoints() throws Exception {
        mvc.perform(post("/api/eval/retrieve").with(EMPLOYEE).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"query": "leave"}"""))
                .andExpect(status().isForbidden());
    }

    @Test
    void reindexRechunksTheCollectionWithTheRequestedOverlap() throws Exception {
        try {
            mvc.perform(post("/api/eval/reindex").with(HR).contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"overlapPercent": 0}"""))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.documents").value(10))
                    .andExpect(jsonPath("$.ingested").value(10))
                    .andExpect(jsonPath("$.indexSignature", startsWith("size=200;overlap=0;")));
            // Retrieval uses the new chunks straight away.
            mvc.perform(post("/api/eval/retrieve").with(HR).contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"query": "salary band for grade L4", "topK": 3}"""))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.chunks[*].documentId", hasItem("COMP-FRAMEWORK")));
            mvc.perform(post("/api/eval/reindex").with(HR).contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"overlapPercent": 51}"""))
                    .andExpect(status().isBadRequest());
            mvc.perform(post("/api/eval/reindex").with(EMPLOYEE).contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isForbidden());
        } finally {
            // Restore the configured chunking for the other tests sharing this context.
            mvc.perform(post("/api/eval/reindex").with(HR).contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.indexSignature", startsWith("size=200;overlap=20;")));
        }
    }

    @Test
    void invalidRequestsAreRejected() throws Exception {
        mvc.perform(post("/api/eval/retrieve").with(HR).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"query": " ", "topK": 3}"""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        mvc.perform(post("/api/eval/retrieve").with(HR).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"query": "leave", "topK": 0}"""))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/eval/retrieve").with(HR).contentType(MediaType.APPLICATION_JSON)
                        .content("not json"))
                .andExpect(status().isBadRequest());
    }
}
