package com.kvn.promptstore.web;

import java.io.Serial;

/** Maps to HTTP 400 (e.g. invalid regex, missing workspace). */
public class BadRequestException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 1L;

    public BadRequestException(String message) {
        super(message);
    }
}
