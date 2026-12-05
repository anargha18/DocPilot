package com.docpilot.common.domain;

/** A requested aggregate does not exist. The API maps it to HTTP 404. */
public class NotFoundException extends RuntimeException {

    public NotFoundException(String aggregate, Object id) {
        super(aggregate + " not found: " + id);
    }
}
