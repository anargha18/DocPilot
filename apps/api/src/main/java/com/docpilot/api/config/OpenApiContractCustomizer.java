package com.docpilot.api.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import org.jspecify.annotations.Nullable;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AssignableTypeFilter;
import org.springframework.stereotype.Component;
import org.springframework.util.ClassUtils;

import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Makes the OpenAPI document precise enough to generate the web client's types from it (Phase 6, ADR-0010).
 * <ul>
 *   <li>Response records: every component is {@code required} (Jackson always writes it); components annotated with
 *       JSpecify {@link Nullable} get {@code "null"} added to their type.</li>
 *   <li>Request records ({@code *Request}): components are required unless annotated {@link Nullable}.</li>
 *   <li>Every 4xx/5xx response gets the {@code ErrorResponse} body written by {@code GlobalExceptionHandler}.</li>
 * </ul>
 */
@Component
public class OpenApiContractCustomizer implements OpenApiCustomizer {

    static final String DTO_PACKAGE = "com.docpilot.api.dto";
    static final String ERROR_SCHEMA = "ErrorResponse";

    private final Map<String, Class<?>> records = scanRecords();

    @Override
    public void customise(OpenAPI openApi) {
        if (openApi.getComponents() == null || openApi.getComponents().getSchemas() == null) {
            return;
        }
        openApi.getComponents().getSchemas().forEach((name, schema) -> {
            Class<?> type = recordFor(name);
            if (type != null) {
                applyNullability(type, schema);
            }
        });
        openApi.getComponents().addSchemas(ERROR_SCHEMA, errorSchema());
        addErrorBodies(openApi);
    }

    private void applyNullability(Class<?> type, Schema<?> schema) {
        Map<String, Schema> properties = schema.getProperties();
        if (properties == null) {
            return;
        }
        boolean request = type.getSimpleName().endsWith("Request");
        List<String> required = new ArrayList<>();
        for (RecordComponent component : type.getRecordComponents()) {
            Schema<?> property = properties.get(component.getName());
            if (property == null) {
                continue;
            }
            boolean nullable = component.getAnnotatedType().isAnnotationPresent(Nullable.class);
            if (request) {
                if (!nullable) {
                    required.add(component.getName());
                }
            } else {
                required.add(component.getName());
                if (nullable) {
                    properties.put(component.getName(), withNull(property));
                }
            }
        }
        schema.setRequired(required);
    }

    /** OpenAPI 3.1: {@code type: [x, "null"]}; a referenced schema becomes {@code oneOf: [$ref, null]}. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Schema<?> withNull(Schema<?> property) {
        if (property.get$ref() != null) {
            Schema wrapper = new Schema<>();
            wrapper.setOneOf(List.of(new Schema<>().$ref(property.get$ref()), nullSchema()));
            return wrapper;
        }
        Set<String> types = property.getTypes() != null ? new LinkedHashSet<>(property.getTypes()) : new LinkedHashSet<>();
        if (types.isEmpty() && property.getType() != null) {
            types.add(property.getType());
        }
        types.add("null");
        property.setTypes(types);
        return property;
    }

    private static Schema<?> nullSchema() {
        Schema<?> schema = new Schema<>();
        schema.setTypes(new LinkedHashSet<>(Set.of("null")));
        return schema;
    }

    private static Schema<?> errorSchema() {
        Map<String, Schema> properties = new LinkedHashMap<>();
        properties.put("timestamp", typed("string").format("date-time"));
        properties.put("status", typed("integer").format("int32"));
        properties.put("error", typed("string").description("HTTP reason phrase or error category"));
        properties.put("message", typed("string").description("Safe, human-readable message"));
        Schema<?> schema = typed("object");
        schema.setProperties(properties);
        schema.setRequired(List.of("timestamp", "status", "error", "message"));
        schema.setDescription("Body of every error response");
        return schema;
    }

    private static Schema<?> typed(String type) {
        Schema<?> schema = new Schema<>();
        schema.setTypes(new LinkedHashSet<>(Set.of(type)));
        return schema;
    }

    private static void addErrorBodies(OpenAPI openApi) {
        if (openApi.getPaths() == null) {
            return;
        }
        openApi.getPaths().values().forEach(path -> path.readOperations().forEach(operation -> {
            if (operation.getResponses() == null) {
                return;
            }
            operation.getResponses().forEach((code, response) -> {
                if (isError(code)) {
                    setErrorBody(response);
                }
            });
        }));
    }

    private static boolean isError(String code) {
        return code.length() == 3 && (code.charAt(0) == '4' || code.charAt(0) == '5');
    }

    private static void setErrorBody(ApiResponse response) {
        Schema<?> ref = new Schema<>().$ref("#/components/schemas/" + ERROR_SCHEMA);
        response.setContent(new Content().addMediaType(org.springframework.http.MediaType.APPLICATION_JSON_VALUE,
                new MediaType().schema(ref)));
    }

    /** A record by schema name; generic records ({@code PageResponse<T>}) are named {@code PageResponse<T's name>}. */
    private @Nullable Class<?> recordFor(String schemaName) {
        Class<?> exact = records.get(schemaName);
        if (exact != null) {
            return exact;
        }
        return records.values().stream()
                .filter(type -> type.getTypeParameters().length > 0 && schemaName.startsWith(type.getSimpleName()))
                .findFirst()
                .orElse(null);
    }

    private static Map<String, Class<?>> scanRecords() {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false) {
            @Override
            protected boolean isCandidateComponent(AnnotatedBeanDefinition definition) {
                return definition.getMetadata().isIndependent();
            }
        };
        scanner.addIncludeFilter(new AssignableTypeFilter(Record.class));
        Map<String, Class<?>> found = new LinkedHashMap<>();
        for (BeanDefinition definition : scanner.findCandidateComponents(DTO_PACKAGE)) {
            Class<?> type = ClassUtils.resolveClassName(definition.getBeanClassName(),
                    OpenApiContractCustomizer.class.getClassLoader());
            found.put(type.getSimpleName(), type);
        }
        return Map.copyOf(found);
    }
}
