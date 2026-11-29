package com.docpilot.common.storage;

import java.io.InputStream;

public interface StorageService {

    /** Stores the bytes and returns the generated storage key. Throws {@link StorageException} on failure. */
    String upload(String filename, byte[] data, String contentType);

    /** Opens the stored object. Throws {@link StorageException} if it cannot be read. */
    InputStream download(String storageKey);

    /** True if the bucket is reachable (used by the health indicator). */
    boolean isAvailable();
}
