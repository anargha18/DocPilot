package com.docpilot.ai.prompt;

import com.docpilot.ai.AiProperties;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Versioned prompts on the classpath: {@code prompts/<id>/<version>/system.st} and {@code user.st}. The active
 * version of each prompt comes from {@code docpilot.ai.prompts.<id>} (default {@code v1}); a new version is a new
 * folder, so old versions stay reproducible and can be compared in the eval harness (ADR-0011).
 */
public class PromptCatalog {

    public static final String ANALYSIS = "analysis";
    public static final String ANALYSIS_SECTION = "analysis-section";
    public static final String ANALYSIS_MERGE = "analysis-merge";
    public static final String EMAIL = "email";
    public static final String SOCIAL = "social";
    public static final List<String> ALL = List.of(ANALYSIS, ANALYSIS_SECTION, ANALYSIS_MERGE, EMAIL, SOCIAL);

    private static final String DEFAULT_VERSION = "v1";

    private final Map<String, String> activeVersions;
    private final Map<String, PromptSpec> cache = new ConcurrentHashMap<>();

    public PromptCatalog(AiProperties properties) {
        this(properties.getPrompts());
    }

    public PromptCatalog(Map<String, String> activeVersions) {
        this.activeVersions = Map.copyOf(activeVersions);
        // Fail at startup, not on the first document, if a configured version does not exist
        ALL.forEach(this::active);
    }

    /** The active version of a prompt. */
    public PromptSpec active(String id) {
        return version(id, activeVersions.getOrDefault(id, DEFAULT_VERSION));
    }

    /** A specific version (the eval harness compares versions). */
    public PromptSpec version(String id, String version) {
        return cache.computeIfAbsent(id + "/" + version, key -> load(id, version));
    }

    private static PromptSpec load(String id, String version) {
        String system = read("prompts/" + id + "/" + version + "/system.st");
        String user = read("prompts/" + id + "/" + version + "/user.st");
        return new PromptSpec(id, version, system, user, fingerprint(system, user));
    }

    private static String read(String path) {
        Resource resource = new ClassPathResource(path);
        if (!resource.exists()) {
            throw new IllegalStateException("Prompt template not found on the classpath: " + path);
        }
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read prompt template " + path, e);
        }
    }

    private static String fingerprint(String system, String user) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(system.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(user.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest()).substring(0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
