package com.northwind.investigator.investigation.stage;

import com.northwind.investigator.common.InvalidRequestException;
import com.northwind.investigator.config.InvestigatorProperties;
import com.northwind.investigator.investigation.Investigation;
import com.northwind.investigator.investigation.InvestigationRepository;
import com.northwind.investigator.investigation.InvestigationRequest;
import com.northwind.investigator.investigation.TestAccess;
import com.northwind.investigator.security.AccessScope;
import com.northwind.investigator.security.Role;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InputValidatorTest {

    private static final AccessScope EMPLOYEE = AccessScope.of("employee", Role.EMPLOYEE);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-01-15T10:00:00Z"), ZoneOffset.UTC);
    private static final String PARENT = "11111111-1111-1111-1111-111111111111";

    private final Map<String, Investigation> stored = new HashMap<>();
    private final InputValidator validator = new InputValidator(repository(), properties(100), CLOCK);

    /** Only findById is used by the validator. */
    private InvestigationRepository repository() {
        return (InvestigationRepository) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{InvestigationRepository.class}, (proxy, method, args) -> {
                    if (method.getName().equals("findById")) {
                        return Optional.ofNullable(stored.get((String) args[0]));
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static InvestigatorProperties properties(int maxLength) {
        return new InvestigatorProperties(new InvestigatorProperties.Documents("classpath:x"),
                new InvestigatorProperties.Chunking(200, 10), new InvestigatorProperties.Embedding("file:x", "./x", 256),
                new InvestigatorProperties.Retrieval(20, 20, 60, 5, 0.2),
                new InvestigatorProperties.Llm("mock", Duration.ofSeconds(1), 1, 10),
                new InvestigatorProperties.Query(maxLength));
    }

    private void storeParent(String owner, boolean askedForClarification) {
        Investigation parent = new Investigation(PARENT, owner, Role.EMPLOYEE, "How much leave?", null, null,
                "How much leave?", LocalDate.of(2026, 1, 15), Instant.now());
        TestAccess.finish(parent, askedForClarification);
        stored.put(PARENT, parent);
    }

    @Test
    void acceptsTrimmedQuestionAndDefaultsAsOfToToday() {
        var input = validator.validate(InvestigationRequest.question("  How much leave?  "), EMPLOYEE);
        assertThat(input.question()).isEqualTo("How much leave?");
        assertThat(input.investigatedText()).isEqualTo("How much leave?");
        assertThat(input.asOf()).isEqualTo(LocalDate.of(2026, 1, 15));
    }

    @Test
    void rejectsEmptyOversizedAndControlCharacters() {
        assertThatThrownBy(() -> validator.validate(InvestigationRequest.question(" "), EMPLOYEE))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> validator.validate(InvestigationRequest.question("x".repeat(101)), EMPLOYEE))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("100");
        assertThatThrownBy(() -> validator.validate(InvestigationRequest.question("leave\u0000?"), EMPLOYEE))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> validator.validate(null, EMPLOYEE)).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> validator.validate(new InvestigationRequest("q", null, null,
                LocalDate.of(1800, 1, 1)), EMPLOYEE)).isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void rejectsMixedOrIncompleteFollowUps() {
        assertThatThrownBy(() -> validator.validate(new InvestigationRequest("q", null, "India", null), EMPLOYEE))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> validator.validate(new InvestigationRequest("q", PARENT, "India", null), EMPLOYEE))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> validator.validate(InvestigationRequest.followUp("not-a-uuid", "India"), EMPLOYEE))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> validator.validate(InvestigationRequest.followUp(PARENT, "India"), EMPLOYEE))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("unknown");
    }

    @Test
    void followUpConcatenatesTheClarificationVerbatim() {
        storeParent("employee", true);
        var input = validator.validate(InvestigationRequest.followUp(PARENT, " I work in India "), EMPLOYEE);
        assertThat(input.investigatedText()).isEqualTo("How much leave? I work in India");
        assertThat(input.followUpTo()).isEqualTo(PARENT);
        assertThat(input.clarification()).isEqualTo("I work in India");
    }

    @Test
    void followUpToAnotherUsersInvestigationIsForbidden() {
        storeParent("someone-else", true);
        assertThatThrownBy(() -> validator.validate(InvestigationRequest.followUp(PARENT, "India"), EMPLOYEE))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void onlyAClarificationRequestCanBeFollowedUp() {
        storeParent("employee", false);
        assertThatThrownBy(() -> validator.validate(InvestigationRequest.followUp(PARENT, "India"), EMPLOYEE))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("clarification");
    }
}
