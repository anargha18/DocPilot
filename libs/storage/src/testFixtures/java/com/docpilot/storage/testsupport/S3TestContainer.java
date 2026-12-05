package com.docpilot.storage.testsupport;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/**
 * Real S3-compatible object storage (RustFS, the same image as docker-compose) for integration tests.
 * Import it with {@code @Import(S3TestContainer.class)}; it points {@code docpilot.storage.*} at the container.
 */
@TestConfiguration(proxyBeanMethods = false)
public class S3TestContainer {

    public static final String IMAGE = "rustfs/rustfs:1.0.7";
    public static final String ACCESS_KEY = "test-access-key";
    public static final String SECRET_KEY = "test-secret-key";

    @SuppressWarnings("resource")
    public static GenericContainer<?> newContainer() {
        return new GenericContainer<>(DockerImageName.parse(IMAGE))
                .withEnv("RUSTFS_ACCESS_KEY", ACCESS_KEY)
                .withEnv("RUSTFS_SECRET_KEY", SECRET_KEY)
                .withExposedPorts(9000)
                .waitingFor(Wait.forHttp("/health").forPort(9000).forStatusCode(200));
    }

    @Bean
    GenericContainer<?> s3Container() {
        GenericContainer<?> container = newContainer();
        container.start();
        return container;
    }

    @Bean
    DynamicPropertyRegistrar s3StorageProperties(@Qualifier("s3Container") GenericContainer<?> s3Container) {
        return registry -> {
            registry.add("docpilot.storage.endpoint",
                    () -> "http://" + s3Container.getHost() + ":" + s3Container.getMappedPort(9000));
            registry.add("docpilot.storage.access-key", () -> ACCESS_KEY);
            registry.add("docpilot.storage.secret-key", () -> SECRET_KEY);
            registry.add("docpilot.storage.path-style-access", () -> "true");
        };
    }
}
