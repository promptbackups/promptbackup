package com.kvn.promptstore.web;

import java.io.Serial;

/** Maps to HTTP 502: another service this one needs didn't give a usable answer; trying again is fine. */
public class BadGatewayException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 1L;

    public BadGatewayException(String message) {
        super(message);
    }
}
