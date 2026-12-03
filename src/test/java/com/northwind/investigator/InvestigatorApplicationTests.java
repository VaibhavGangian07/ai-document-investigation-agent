package com.northwind.investigator;

import com.northwind.investigator.config.InvestigatorProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class InvestigatorApplicationTests {

    @Autowired
    InvestigatorProperties properties;

    @Test
    void contextLoadsAndBindsConfiguration() {
        assertThat(properties.chunking().sizeTokens()).isEqualTo(200);
        assertThat(properties.retrieval().rrfK()).isEqualTo(60);
        assertThat(properties.llm().provider()).isEqualTo("mock");
    }
}
