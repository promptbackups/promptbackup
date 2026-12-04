package com.kvn.promptstore.template;

/** What "Save as template" and "Edit" send: the name and the prompt text with its {@code {{fields}}}. */
public record TemplateRequest(String name, String body) {
}
