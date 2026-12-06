package com.docpilot.api.config;

import com.docpilot.api.security.AuthenticatedUser;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.JsonNode;

import java.util.List;

@Configuration
public class OpenApiConfig {

    public static final String BEARER_AUTH = "BearerAuth";

    static {
        // Controllers receive the caller as a method parameter; it comes from the access token, not the request
        SpringDocUtils.getConfig().addRequestWrapperToIgnore(AuthenticatedUser.class)
                // Free-form JSON (audit details) and the SSE stream are not Java object models
                .replaceWithSchema(JsonNode.class, new ObjectSchema().additionalProperties(Boolean.TRUE).description("Free-form JSON object"))
                .replaceWithSchema(SseEmitter.class, new StringSchema().description("text/event-stream"));
    }

    @Bean
    public OpenAPI docPilotOpenAPI() {
        return new OpenAPI()
                .info(new Info()
                        .title("DocPilot REST API")
                        .version("1.0.0")
                        .description("""
                                ### DocPilot — AI-Assisted Organizational Communication Platform
                                
                                DocPilot is an event-driven platform that transforms organizational documents into ready-to-use communications:
                                - **AI Document Analysis & RAG**: Extracts key facts, identifies organizational context, and indexes embeddings into PostgreSQL with pgvector.
                                - **AI Content Generation**: Generates contextual Emails and Social Media posts grounded in source documents.
                                - **Review & Approval**: Supports exactly one round of user edits and requires explicit approval before dispatch.
                                - **Reliable Execution**: Asynchronous dispatch via Kafka with Transactional Outbox, idempotency, and Dead Letter Queue management.
                                """)
                        .contact(new Contact()
                                .name("DocPilot Engineering Team")
                                .email("engineering@docpilot.internal"))
                        .license(new License()
                                .name("Apache 2.0")
                                .url("https://www.apache.org/licenses/LICENSE-2.0")))
                .servers(List.of(
                        new Server().url("http://localhost:8080").description("Local Development Server"),
                        new Server().url("/").description("Current Server Context")
                ))
                .components(new Components()
                        .addSecuritySchemes(BEARER_AUTH, new SecurityScheme()
                                .name(BEARER_AUTH)
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")
                                .description("Access token from `POST /api/v1/auth/login` (valid 15 minutes; "
                                        + "renew with `POST /api/v1/auth/refresh`, which uses the refresh cookie)")
                        ))
                .addSecurityItem(new SecurityRequirement().addList(BEARER_AUTH));
    }
}
