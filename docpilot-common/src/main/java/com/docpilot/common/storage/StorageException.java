package com.docpilot.common.storage;

/** Raised when the object store cannot complete an operation. Never swallowed: callers fail loudly. */
public class StorageException extends RuntimeException {
    public StorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
