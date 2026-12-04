package com.kvn.promptstore.web;

/** The database has not been reached (yet): mapped to 503 "Database unavailable". */
public class DatabaseUnavailableException extends RuntimeException {

    public DatabaseUnavailableException(String message) {
        super(message);
    }
}
