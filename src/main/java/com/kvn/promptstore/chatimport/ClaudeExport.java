package com.kvn.promptstore.chatimport;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * Turns one conversation of a Claude.ai download ({@code conversations.json}) into exchanges. Messages are a list
 * ({@code chat_messages}: sender human/assistant, {@code content} blocks); only {@code text} blocks are kept, not
 * thinking or tool use. When messages carry {@code parent_message_uuid} (an edited question forks the chat), the
 * branch ending at the newest message is the one kept. The format is not documented by Anthropic, so anything
 * unexpected is skipped, never fatal.
 */
final class ClaudeExport {

    private ClaudeExport() {
    }

    static boolean matches(JsonNode conversation) {
        return conversation != null && conversation.path("chat_messages").isArray();
    }

    static List<ChatExchange> exchanges(JsonNode conversation) {
        JsonNode messages = conversation.path("chat_messages");
        if (!messages.isArray()) {
            return List.of();
        }
        String id = ChatGptExport.text(conversation.get("uuid"));
        String title = ChatGptExport.text(conversation.get("name"));
        String model = ChatGptExport.text(conversation.get("model"));
        Instant lastTime = time(conversation.get("created_at"));

        List<ChatExchange> exchanges = new ArrayList<>();
        String prompt = null;
        Instant promptTime = null;
        List<String> answer = new ArrayList<>();
        for (JsonNode message : visible(messages)) {
            Instant at = time(message.get("created_at"));
            lastTime = at != null ? at : lastTime;
            String sender = ChatGptExport.text(message.get("sender"));
            if ("human".equals(sender) && !onlyToolResults(message)) {
                String text = body(message);
                if (text != null) {
                    if (prompt != null) {
                        exchanges.add(exchange(id, title, prompt, answer, model, promptTime));
                    }
                    prompt = text;
                    promptTime = lastTime;
                    answer = new ArrayList<>();
                }
            } else if ("assistant".equals(sender) && prompt != null) {
                String text = body(message);
                if (text != null) {
                    answer.add(text);
                }
            }
        }
        if (prompt != null) {
            exchanges.add(exchange(id, title, prompt, answer, model, promptTime));
        }
        return exchanges;
    }

    private static ChatExchange exchange(String id, String title, String prompt, List<String> answer, String model,
            Instant at) {
        return new ChatExchange(id, title, prompt, answer.isEmpty() ? null : String.join("\n\n", answer), model, at);
    }

    /** The messages in order; with parent links, only the branch that ends at the newest message. */
    private static List<JsonNode> visible(JsonNode messages) {
        List<JsonNode> all = new ArrayList<>();
        boolean linked = false;
        for (JsonNode message : messages.values()) {
            if (message.isObject()) {
                all.add(message);
                linked |= ChatGptExport.text(message.get("parent_message_uuid")) != null;
            }
        }
        if (!linked) {
            return all;
        }
        Map<String, JsonNode> byId = new HashMap<>();
        JsonNode newest = null;
        Instant newestTime = Instant.MIN;
        for (JsonNode message : all) {
            String uuid = ChatGptExport.text(message.get("uuid"));
            if (uuid != null) {
                byId.put(uuid, message);
            }
            Instant at = time(message.get("created_at"));
            if (newest == null || at != null && !at.isBefore(newestTime)) {
                newest = message;
                newestTime = at != null ? at : newestTime;
            }
        }
        List<JsonNode> path = new ArrayList<>();
        Set<JsonNode> seen = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (JsonNode m = newest; m != null && seen.add(m);
                m = byId.get(ChatGptExport.text(m.get("parent_message_uuid")))) {
            path.add(m);
            if (ChatGptExport.text(m.get("parent_message_uuid")) == null) {
                break;
            }
        }
        Collections.reverse(path);
        return path;
    }

    /** A "human" turn that only hands tool output back to the model. */
    private static boolean onlyToolResults(JsonNode message) {
        JsonNode content = message.path("content");
        if (!content.isArray() || content.isEmpty()) {
            return false;
        }
        for (JsonNode block : content.values()) {
            if (!"tool_result".equals(ChatGptExport.text(block.get("type")))) {
                return false;
            }
        }
        return true;
    }

    /** The text blocks (or the plain text when there are none) and a marker line per attached file. */
    private static String body(JsonNode message) {
        List<String> texts = new ArrayList<>();
        for (JsonNode block : message.path("content").values()) {
            String text = ChatGptExport.text(block.get("text"));
            if ("text".equals(ChatGptExport.text(block.get("type"))) && text != null && !text.isEmpty()) {
                texts.add(text);
            }
        }
        String plain = ChatGptExport.text(message.get("text"));
        if (texts.isEmpty() && plain != null && !plain.isBlank()) {
            texts.add(plain);
        }
        List<String> lines = new ArrayList<>();
        if (!texts.isEmpty()) {
            lines.add(String.join("\n\n", texts));
        }
        for (String list : List.of("attachments", "files")) {
            for (JsonNode file : message.path(list).values()) {
                if (file.isObject()) {
                    lines.add(ChatExchange.file(ChatGptExport.text(file.get("file_name"))));
                }
            }
        }
        String joined = String.join("\n", lines);
        return joined.isBlank() ? null : joined;
    }

    /** ISO-8601 with an offset ("2026-01-15T10:30:00.000Z") → Instant; null when absent or unreadable. */
    static Instant time(JsonNode value) {
        String text = ChatGptExport.text(value);
        if (text == null) {
            return null;
        }
        try {
            return OffsetDateTime.parse(text).toInstant();
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
