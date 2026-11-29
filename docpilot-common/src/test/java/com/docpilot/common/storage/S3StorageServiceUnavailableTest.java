package com.docpilot.common.storage;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.S3Client;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** F-04: with the store unreachable, operations fail with StorageException; nothing is kept in memory. */
class S3StorageServiceUnavailableTest {

    @Test
    @DisplayName("Unreachable object storage: upload and download fail loudly and health reports unavailable")
    void unreachableStoreFailsLoudly() {
        StorageProperties props = new StorageProperties("http://localhost:1", "us-east-1", "key", "secret",
                "bucket", true, true);
        try (S3Client client = new StorageConfiguration().s3Client(props)) {
            S3StorageService service = new S3StorageService(client, props);

            assertThatThrownBy(() -> service.upload("a.txt", "x".getBytes(StandardCharsets.UTF_8), "text/plain"))
                    .isInstanceOf(StorageException.class);
            assertThatThrownBy(() -> service.download("documents/x/a.txt"))
                    .isInstanceOf(StorageException.class);
            assertThat(service.isAvailable()).isFalse();
        }
    }

    @Test
    @DisplayName("File name sanitizing")
    void sanitize() {
        assertThat(S3StorageService.sanitize(null)).isEqualTo("unnamed");
        assertThat(S3StorageService.sanitize("..")).isEqualTo("unnamed");
        assertThat(S3StorageService.sanitize("C:\\docs\\Q3 report.pdf")).isEqualTo("Q3_report.pdf");
        assertThat(S3StorageService.sanitize("ok-name_1.txt")).isEqualTo("ok-name_1.txt");
    }
}
