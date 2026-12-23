package com.kvn.promptstore.web;

import java.io.Serial;

/** The drive PromptBackup writes to is full: 507, with what to do in the message. */
public class InsufficientStorageException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 1L;

    public InsufficientStorageException(String message) {
        super(message);
    }
}
