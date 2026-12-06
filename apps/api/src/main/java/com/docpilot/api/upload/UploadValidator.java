package com.docpilot.api.upload;

import org.apache.tika.Tika;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Validates an upload before anything is stored (F-11).
 * <ul>
 *   <li>Size: rejected above {@code spring.servlet.multipart.max-file-size} (the servlet container enforces the
 *       same limit while parsing; this check also covers callers that bypass it).</li>
 *   <li>Type: decided from the <b>content</b> (magic bytes, Apache Tika), never from the client's
 *       {@code Content-Type} header. Allowed: PDF, DOCX, plain text. The detected type is what gets stored.</li>
 *   <li>File name: reduced to a safe display name (no path, no control characters, at most 255 characters).</li>
 * </ul>
 */
@Component
public class UploadValidator {

    public static final String PDF = "application/pdf";
    public static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    public static final String TEXT = "text/plain";

    static final int MAX_FILENAME_LENGTH = 255;
    private static final Pattern UNSAFE_CHARACTERS = Pattern.compile("[\\p{Cntrl}\\p{Zl}\\p{Zp}\"<>|*?:]");

    /** Detection only (tika-core has no parsers); text extraction happens in the worker. */
    private final Tika tika = new Tika();
    private final DataSize maxFileSize;

    public UploadValidator(@Value("${spring.servlet.multipart.max-file-size:10MB}") DataSize maxFileSize) {
        this.maxFileSize = maxFileSize;
    }

    public ValidatedUpload validate(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Cannot upload an empty file");
        }
        if (file.getSize() > maxFileSize.toBytes()) {
            throw new FileTooLargeException(maxFileSize);
        }
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read uploaded file contents", e);
        }
        String filename = sanitizeFilename(file.getOriginalFilename());
        return new ValidatedUpload(filename, detectType(content, filename), content);
    }

    /** The canonical content type of an allowed document, or {@link UnsupportedFileTypeException}. */
    String detectType(byte[] content, String filename) {
        String detected = tika.detect(content);
        return switch (detected) {
            case PDF -> PDF;
            case TEXT -> TEXT;
            case DOCX -> DOCX;
            // DOCX is a ZIP container; by content alone Tika reports the container type. Accept it only for a
            // .docx name; anything that is not really a Word document fails text extraction in the worker.
            case "application/x-tika-ooxml", "application/zip" -> {
                if (filename.toLowerCase(Locale.ROOT).endsWith(".docx")) {
                    yield DOCX;
                }
                throw new UnsupportedFileTypeException(detected);
            }
            default -> throw new UnsupportedFileTypeException(detected);
        };
    }

    /** Keeps the last path segment, drops control and reserved characters, limits the length. */
    static String sanitizeFilename(String original) {
        if (original == null) {
            return "unnamed";
        }
        String name = original.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1);
        name = UNSAFE_CHARACTERS.matcher(name).replaceAll("_").strip();
        while (name.startsWith(".")) {
            name = name.substring(1);
        }
        if (name.isBlank()) {
            return "unnamed";
        }
        if (name.length() > MAX_FILENAME_LENGTH) {
            int dot = name.lastIndexOf('.');
            String extension = dot > 0 && name.length() - dot <= 10 ? name.substring(dot) : "";
            name = name.substring(0, MAX_FILENAME_LENGTH - extension.length()) + extension;
        }
        return name;
    }

    public record ValidatedUpload(String filename, String contentType, byte[] content) {
        public long size() {
            return content.length;
        }
    }

    /** 415: the content is not one of the supported document types. */
    public static class UnsupportedFileTypeException extends RuntimeException {
        public UnsupportedFileTypeException(String detectedType) {
            super("Unsupported file type (" + detectedType + "). Upload a PDF, DOCX or plain text file.");
        }
    }

    /** 413: the file exceeds the configured maximum size. */
    public static class FileTooLargeException extends RuntimeException {
        public FileTooLargeException(DataSize max) {
            super("File too large; the maximum size is " + max.toMegabytes() + " MB");
        }
    }
}
