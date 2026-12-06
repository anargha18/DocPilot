package com.docpilot.api.upload;

import com.docpilot.api.upload.UploadValidator.FileTooLargeException;
import com.docpilot.api.upload.UploadValidator.UnsupportedFileTypeException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.util.unit.DataSize;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** F-11: uploads are checked by size and by content, never by the client's Content-Type. */
class UploadValidatorTest {

    private final UploadValidator validator = new UploadValidator(DataSize.ofMegabytes(10));

    @Test
    @DisplayName("PDF, DOCX and plain text are accepted; the detected type wins over the client's header")
    void acceptsSupportedTypesByContent() throws IOException {
        assertThat(validate("report.pdf", "application/octet-stream", "%PDF-1.7\n1 0 obj\n<<>>\nendobj\n".getBytes())
                .contentType()).isEqualTo(UploadValidator.PDF);
        assertThat(validate("notes.txt", "application/pdf", "Plain notes, café ünïcode.\n".getBytes(StandardCharsets.UTF_8))
                .contentType()).isEqualTo(UploadValidator.TEXT);
        assertThat(validate("policy.docx", "application/octet-stream", docx()).contentType())
                .isEqualTo(UploadValidator.DOCX);
    }

    @Test
    @DisplayName("Executables, images, HTML and archives are rejected even with a document name and type")
    void rejectsOtherContent() throws IOException {
        byte[] windowsExe = new byte[256];
        windowsExe[0] = 'M';
        windowsExe[1] = 'Z';
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 0, 0, 0, 0x0d, 'I', 'H', 'D', 'R'};
        assertThatThrownBy(() -> validate("invoice.pdf", "application/pdf", windowsExe))
                .isInstanceOf(UnsupportedFileTypeException.class);
        assertThatThrownBy(() -> validate("scan.pdf", "application/pdf", png))
                .isInstanceOf(UnsupportedFileTypeException.class);
        assertThatThrownBy(() -> validate("page.txt", "text/plain",
                "<!DOCTYPE html><html><script>alert(1)</script></html>".getBytes()))
                .isInstanceOf(UnsupportedFileTypeException.class);
        assertThatThrownBy(() -> validate("archive.zip", "application/zip", docx()))
                .isInstanceOf(UnsupportedFileTypeException.class);
    }

    @Test
    @DisplayName("Empty files are 400, files over the limit are 413")
    void rejectsEmptyAndOversized() {
        assertThatThrownBy(() -> validate("a.txt", "text/plain", new byte[0]))
                .isInstanceOf(IllegalArgumentException.class);
        UploadValidator tiny = new UploadValidator(DataSize.ofBytes(10));
        assertThatThrownBy(() -> tiny.validate(new MockMultipartFile("file", "a.txt", "text/plain",
                "more than ten bytes".getBytes())))
                .isInstanceOf(FileTooLargeException.class);
    }

    @Test
    @DisplayName("File names lose paths, control and reserved characters, leading dots, and excess length")
    void sanitizesFileNames() {
        assertThat(UploadValidator.sanitizeFilename("../../etc/passwd")).isEqualTo("passwd");
        assertThat(UploadValidator.sanitizeFilename("C:\\Users\\me\\report.pdf")).isEqualTo("report.pdf");
        assertThat(UploadValidator.sanitizeFilename("re\u0000po\nrt<1>.txt")).isEqualTo("re_po_rt_1_.txt");
        assertThat(UploadValidator.sanitizeFilename(".hidden")).isEqualTo("hidden");
        assertThat(UploadValidator.sanitizeFilename("  ")).isEqualTo("unnamed");
        assertThat(UploadValidator.sanitizeFilename(null)).isEqualTo("unnamed");
        String longName = UploadValidator.sanitizeFilename("a".repeat(400) + ".docx");
        assertThat(longName).hasSize(UploadValidator.MAX_FILENAME_LENGTH).endsWith(".docx");
    }

    private UploadValidator.ValidatedUpload validate(String name, String type, byte[] content) {
        return validator.validate(new MockMultipartFile("file", name, type, content));
    }

    /** A minimal OOXML word-processing package. */
    static byte[] docx() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("[Content_Types].xml"));
            zip.write("""
                    <?xml version="1.0" encoding="UTF-8"?>
                    <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                    <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
                    </Types>""".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            zip.write("<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"/>"
                    .getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }
}
