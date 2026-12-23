package com.kvn.promptstore.web;

import java.io.Serial;

/**
 * The account's plan has no room for another chat: nothing is wrong with the request, and it can be sent again once
 * there is. A {@link BadRequestException} too, so whatever already reports those keeps the message.
 */
public class PlanLimitException extends BadRequestException {
    @Serial
    private static final long serialVersionUID = 1L;

    public static final String CODE = "chat_limit";

    public PlanLimitException(String message) {
        super(message);
    }
}
