package com.kvn.promptstore.template;

import java.time.Instant;

/** How often a prompt of the library was used on this PC, and when last: what counting one more use answers. */
public record TemplateUses(int useCount, Instant lastUsedAt) {
}
