package com.kvn.promptstore.airead;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * One read of an AI tool, as its user sees it: when; which tool ({@code client}: its name, null when it doesn't say;
 * {@code userAgent}: how it called itself); the MCP tool it used and what it asked ({@code asked}: the tool's
 * arguments, long texts cut short); how many there were ({@code found}: matches, the conversation's questions, the
 * workspaces); how many chats and notes it was given ({@code given}), those still here ({@code chats}, {@code notes},
 * in the order it got them) and how many of them were deleted since ({@code gone}); how many of what the user marked
 * in those chats went along with them ({@code marks}, by kind: "decision", "question", "dead_end", and "highlight" for
 * a plain one, in that order; kinds with none left out).
 */
public record AiRead(long id, OffsetDateTime readAt, String tool, String client, String userAgent, JsonNode asked,
        int found, int given, int gone, List<Chat> chats, List<Note> notes, Map<String, Integer> marks) {

    /** A chat it was given: its workspace, its conversation's name (null: none), its question (cut short), its tool. */
    public record Chat(long id, String workspace, String title, String question, String source) {
    }

    /** A note it was given: its workspace, notebook and title. */
    public record Note(long id, String workspace, String notebook, String title) {
    }
}
