package com.docpilot.storage;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import com.docpilot.storage.testsupport.S3TestContainer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Round-trips objects through a real S3-compatible server (RustFS) using the AWS SDK. */
@Import(S3TestContainer.class)
@TestPropertySource(properties = "docpilot.storage.bucket=integration-test-bucket")
@SpringBootTest
@ActiveProfiles("test")
class S3StorageServiceIntegrationTest {

    @Autowired
    private StorageService storageService;

    @Test
    @DisplayName("Creates the bucket, uploads an object and downloads identical bytes")
    void uploadAndDownload() throws IOException {
        byte[] bytes = "Confidential Q3 Executive Summary Content for DocPilot".getBytes(StandardCharsets.UTF_8);

        String key = storageService.upload("executive_summary.pdf", bytes, "application/pdf");

        assertThat(key).startsWith("documents/").endsWith("/executive_summary.pdf");
        try (InputStream in = storageService.download(key)) {
            assertThat(in.readAllBytes()).isEqualTo(bytes);
        }
        assertThat(storageService.isAvailable()).isTrue();
    }

    @Test
    @DisplayName("Client-supplied file names cannot inject path segments into the storage key")
    void sanitizesFileNames() {
        String key = storageService.upload("../../etc/pass wd?.txt", "x".getBytes(StandardCharsets.UTF_8), "text/plain");

        assertThat(key).matches("documents/[0-9a-f-]{36}/pass_wd_\\.txt");
    }

    @Test
    @DisplayName("F-04: a missing object raises StorageException instead of falling back to memory")
    void missingObjectFailsLoudly() {
        assertThatThrownBy(() -> storageService.download("documents/does-not-exist/file.txt"))
                .isInstanceOf(StorageException.class);
    }
}
