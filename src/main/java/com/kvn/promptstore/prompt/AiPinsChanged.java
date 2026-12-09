package com.kvn.promptstore.prompt;

/**
 * Conversations were pinned for AI tools or unpinned, or hidden from them or shown again: what AI tools list as
 * pinned changes (published inside the change's transaction; listeners act once it is saved).
 */
public record AiPinsChanged() {
}
