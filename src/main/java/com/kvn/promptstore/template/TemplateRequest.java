package com.kvn.promptstore.template;

import java.util.List;

/**
 * What "Save to library" and "Edit" send: the name, the prompt text with its {@code {{fields}}}, and in the prompt
 * library a description and tags. A description or tags left out (null) are kept as they are when editing, and empty
 * for a new prompt, so a client that knows only the name and the text changes nothing else.
 */
public record TemplateRequest(String name, String body, String description, List<String> tags) {

    public TemplateRequest(String name, String body) {
        this(name, body, null, null);
    }
}
