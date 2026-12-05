package com.kvn.promptstore.web;

import java.io.Serial;

/** Maps to HTTP 409 (duplicate names / duplicate content). */
public class ConflictException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 1L;

    public ConflictException(String message) {
        super(message);
    }
}
