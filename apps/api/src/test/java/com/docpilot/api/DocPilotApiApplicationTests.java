package com.docpilot.api;

import com.docpilot.persistence.testsupport.PostgresTestDatabase;
import org.springframework.context.annotation.Import;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
@Import(PostgresTestDatabase.class)
class DocPilotApiApplicationTests {

    @Test
    void contextLoads() {
    }
}

