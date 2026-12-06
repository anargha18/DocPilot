package com.docpilot.api.config;

import com.docpilot.messaging.dlq.DlqManagementService;
import com.docpilot.persistence.testsupport.PostgresTestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The web client's TypeScript types are generated from {@code web/openapi.json} (ADR-0010). This test fails when
 * the API's OpenAPI document no longer matches that snapshot, so an API change cannot silently break the frontend.
 * <p>
 * To accept a change: {@code ./gradlew :apps:api:test --tests '*OpenApiContractTest' -Ddocpilot.openapi.update=true},
 * then {@code npm run api:types} in {@code web/} and fix the compile errors there.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(PostgresTestDatabase.class)
class OpenApiContractTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private DlqManagementService dlqManagementService;

    private JsonNode spec;

    @BeforeEach
    void loadSpec() throws Exception {
        String json = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        spec = objectMapper.readTree(json);
    }

    @Test
    void matchesTheWebClientSnapshot() throws IOException {
        Path snapshot = Path.of(System.getProperty("docpilot.openapi.snapshot", "../../web/openapi.json"));
        String current = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(spec) + "\n";
        if (Boolean.getBoolean("docpilot.openapi.update")) {
            Files.createDirectories(snapshot.toAbsolutePath().getParent());
            Files.writeString(snapshot, current);
            return;
        }
        if (!Files.exists(snapshot)) {
            fail("Missing OpenAPI snapshot " + snapshot + "; run with -Ddocpilot.openapi.update=true");
        }
        assertThat(objectMapper.readTree(Files.readString(snapshot)))
                .as("OpenAPI document differs from %s. Re-run with -Ddocpilot.openapi.update=true, then run "
                        + "`npm run api:types` in web/ and adapt the frontend.", snapshot)
                .isEqualTo(spec);
    }

    @Test
    void responseRecordsListEveryFieldAsRequiredAndMarkNullableOnes() {
        JsonNode document = spec.at("/components/schemas/DocumentResponse");
        assertThat(texts(document.get("required"))).contains("id", "status", "failureReason", "checksumSha256");
        assertThat(texts(document.at("/properties/failureReason/type"))).containsExactlyInAnyOrder("string", "null");
        assertThat(texts(document.at("/properties/filename/type"))).containsExactly("string");

        JsonNode page = spec.at("/components/schemas/PageResponseDocumentResponse");
        assertThat(texts(page.get("required"))).contains("items", "totalElements");
    }

    @Test
    void requestRecordsRequireOnlyNonNullableFields() {
        JsonNode register = spec.at("/components/schemas/RegisterRequest");
        assertThat(texts(register.get("required"))).containsExactlyInAnyOrder("email", "password");
    }

    @Test
    void errorResponsesUseTheErrorSchemaAndNoWildcardMediaTypes() {
        assertThat(spec.at("/paths/~1api~1v1~1documents~1{id}/get/responses/404/content/application~1json/schema/$ref")
                .asString()).isEqualTo("#/components/schemas/ErrorResponse");
        assertThat(spec.at("/components/schemas/ErrorResponse/required").size()).isEqualTo(4);
        assertThat(spec.toString()).doesNotContain("\"*/*\"");
    }

    private static List<String> texts(JsonNode node) {
        List<String> values = new ArrayList<>();
        if (node != null && node.isArray()) {
            node.forEach(value -> values.add(value.asString()));
        } else if (node != null && node.isString()) {
            values.add(node.asString());
        }
        return values;
    }
}
