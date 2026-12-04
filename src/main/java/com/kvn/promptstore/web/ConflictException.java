package com.kvn.promptstore.web;

/** Maps to HTTP 409 (duplicate names / duplicate content). */
public class ConflictException extends RuntimeException {
    public ConflictException(String message) {
        super(message);
    }
}
