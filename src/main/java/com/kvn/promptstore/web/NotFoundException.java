package com.kvn.promptstore.web;

import java.io.Serial;

/** Maps to HTTP 404. */
public class NotFoundException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 1L;

    public NotFoundException(String message) {
        super(message);
    }
}
