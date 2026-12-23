package com.kvn.promptstore.chatimport;

import java.time.Instant;

/**
 * One exchange read from a ChatGPT or Claude download: the person's message and the answer shown after it
 * ({@code response} is null when the chat ended on a question). Text is exactly what the export holds, plus marker
 * lines where an image or file was.
 */
public record ChatExchange(String conversationId, String title, String prompt, String response, String model,
        Instant at) {

    static final String IMAGE = "[image not imported]";

    /** The same exchange with this question and answer. */
    ChatExchange withText(String prompt, String response) {
        return new ChatExchange(conversationId, title, prompt, response, model, at);
    }

    static String file(String name) {
        return name == null || name.isBlank() ? "[file not imported]" : "[file not imported: " + name + "]";
    }
}
