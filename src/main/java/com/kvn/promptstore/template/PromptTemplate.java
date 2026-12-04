package com.kvn.promptstore.template;

import java.time.Instant;
import java.util.List;
import com.kvn.promptstore.template.Placeholders.Field;

/**
 * A prompt kept for reuse. {@code body} is stored as typed; {@code fields} are its {@code {{placeholders}}} in the order
 * they are first used; {@code command} is its slash-command name in AI tools connected over MCP.
 */
public record PromptTemplate(long id, String name, String command, String body, List<Field> fields, Instant createdAt,
        Instant updatedAt) {
}
