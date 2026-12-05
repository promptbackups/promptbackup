package com.kvn.promptstore.web;

import java.io.Serial;

/** The database has not been reached (yet): mapped to 503 "Database unavailable". */
public class DatabaseUnavailableException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 1L;

    public DatabaseUnavailableException(String message) {
        super(message);
    }
}
