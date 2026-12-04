package com.kvn.promptstore.web;

/** Maps to HTTP 400 (e.g. invalid regex, missing workspace). */
public class BadRequestException extends RuntimeException {
    public BadRequestException(String message) {
        super(message);
    }
}
