package com.kvn.promptstore.chatimport;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * TEST ONLY: ChatGptExport as main had it before PBACKUP-15 kept pictures (copied unchanged but for its name), the
 * golden reference for {@link ChatGptExport.Version#EARLIER} in {@code ChatGptExportGoldenTest}. Never change it.
 *
 * <p>Turns one conversation of a ChatGPT download ({@code conversations.json} or {@code conversations-NNN.json}) into
 * exchanges. A conversation is a tree ({@code mapping}: id → {message, parent, children}); what the person saw is
 * the path from {@code current_node} back to the root. Hidden, system and tool messages, custom instructions,
 * reasoning and tool calls are left out. The format is not documented by OpenAI, so anything unexpected is skipped,
 * never fatal.
 */
final class ChatGptExportBeforePictures {

    private ChatGptExportBeforePictures() {
    }

    static boolean matches(JsonNode conversation) {
        return conversation != null && conversation.path("mapping").isObject();
    }

    static List<ChatExchange> exchanges(JsonNode conversation) {
        JsonNode mapping = conversation.path("mapping");
        if (!mapping.isObject()) {
            return List.of();
        }
        String id = first(text(conversation.get("conversation_id")), text(conversation.get("id")));
        String title = text(conversation.get("title"));
        String defaultModel = text(conversation.get("default_model_slug"));
        Instant lastTime = time(conversation.get("create_time"));

        List<ChatExchange> exchanges = new ArrayList<>();
        Turn turn = null;
        for (JsonNode node : visiblePath(mapping, text(conversation.get("current_node")))) {
            JsonNode message = node.get("message");
            if (message == null || !message.isObject() || hidden(message)) {
                continue;
            }
            Instant at = time(message.get("create_time"));
            lastTime = at != null ? at : lastTime;
            String role = text(message.path("author").get("role"));
            String type = text(message.path("content").get("content_type"));
            boolean readable = "text".equals(type) || "multimodal_text".equals(type);
            if ("user".equals(role) && readable) {
                String prompt = parts(message);
                if (prompt != null) {
                    if (turn != null) {
                        exchanges.add(turn.exchange(id, title, defaultModel));
                    }
                    turn = new Turn(prompt, lastTime);
                }
            } else if (turn != null && "assistant".equals(role) && readable && toEveryone(message)) {
                String answer = parts(message);
                if (answer != null) {
                    String channel = text(message.get("channel"));
                    turn.add(answer, "commentary".equals(channel) || "analysis".equals(channel));
                    String model = text(message.path("metadata").get("model_slug"));
                    turn.model = model != null ? model : turn.model;
                }
            } else if (turn != null && "tool".equals(role)) {
                for (JsonNode part : message.path("content").path("parts").values()) {
                    if (isImage(part)) {
                        turn.add(ChatExchange.IMAGE, false); // e.g. a picture the assistant drew
                    }
                }
            }
        }
        if (turn != null) {
            exchanges.add(turn.exchange(id, title, defaultModel));
        }
        return exchanges;
    }

    /** One question and everything the assistant showed in reply. */
    private static final class Turn {

        final String prompt;
        final Instant at;
        final List<String> answer = new ArrayList<>();
        final List<String> commentary = new ArrayList<>();
        String model;

        Turn(String prompt, Instant at) {
            this.prompt = prompt;
            this.at = at;
        }

        void add(String text, boolean side) {
            (side ? commentary : answer).add(text);
        }

        ChatExchange exchange(String id, String title, String defaultModel) {
            List<String> shown = answer.isEmpty() ? commentary : answer; // commentary only when it's all there is
            String response = shown.isEmpty() ? null : String.join("\n\n", shown);
            return new ChatExchange(id, title, prompt, response, model != null ? model : defaultModel, at);
        }
    }

    /** current_node → root, reversed; without a usable current_node, root → last child at every step. */
    private static List<JsonNode> visiblePath(JsonNode mapping, String current) {
        String id = current != null && mapping.path(current).isObject() ? current : lastLeaf(mapping);
        List<JsonNode> path = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        while (id != null && seen.add(id) && mapping.path(id).isObject()) {
            JsonNode node = mapping.get(id);
            path.add(node);
            id = text(node.get("parent"));
        }
        Collections.reverse(path);
        return path;
    }

    private static String lastLeaf(JsonNode mapping) {
        String root = null;
        for (Map.Entry<String, JsonNode> entry : mapping.properties()) {
            String parent = text(entry.getValue().get("parent"));
            if (parent == null) {
                root = entry.getKey();
                break;
            }
            if (root == null && !mapping.path(parent).isObject()) {
                root = entry.getKey();
            }
        }
        String id = root;
        Set<String> seen = new HashSet<>();
        while (id != null && seen.add(id)) {
            String next = null;
            for (JsonNode child : mapping.path(id).path("children").values()) {
                String childId = text(child);
                if (childId != null && mapping.path(childId).isObject()) {
                    next = childId;
                }
            }
            if (next == null) {
                return id;
            }
            id = next;
        }
        return id;
    }

    private static boolean hidden(JsonNode message) {
        JsonNode weight = message.get("weight");
        return message.path("metadata").path("is_visually_hidden_from_conversation").asBoolean(false)
                || message.path("is_visually_hidden_from_conversation").asBoolean(false)
                || weight != null && weight.isNumber() && weight.asDouble() == 0;
    }

    /** Assistant text meant for the person, not a call to a tool (recipient "python", "dalle.text2im", …). */
    private static boolean toEveryone(JsonNode message) {
        String recipient = text(message.get("recipient"));
        return recipient == null || "all".equals(recipient);
    }

    /** The message's parts as one text: strings as they are, images as a marker line; null when there's nothing. */
    private static String parts(JsonNode message) {
        JsonNode content = message.path("content");
        List<String> pieces = new ArrayList<>();
        JsonNode parts = content.get("parts");
        if (parts != null && parts.isArray()) {
            for (JsonNode part : parts.values()) {
                if (part.isString()) {
                    pieces.add(part.stringValue());
                } else if (isImage(part)) {
                    pieces.add(ChatExchange.IMAGE);
                } else if ("audio_transcription".equals(text(part.get("content_type")))
                        && text(part.get("text")) != null) {
                    pieces.add(text(part.get("text"))); // what was said in a voice chat
                }
            }
        } else if (text(content.get("text")) != null) {
            pieces.add(text(content.get("text")));
        }
        String joined = String.join("\n", pieces);
        return joined.isBlank() ? null : joined;
    }

    private static boolean isImage(JsonNode part) {
        String type = text(part.get("content_type"));
        return part.isObject() && type != null && type.contains("image");
    }

    /** Epoch seconds (with a fraction) → Instant, to the microsecond; null when absent. */
    static Instant time(JsonNode seconds) {
        if (seconds == null || !seconds.isNumber()) {
            return null;
        }
        double value = seconds.asDouble();
        long whole = (long) Math.floor(value);
        long micros = Math.round((value - whole) * 1_000_000);
        return Instant.ofEpochSecond(whole, micros * 1_000);
    }

    static String text(JsonNode node) {
        return node != null && node.isString() ? node.stringValue() : null;
    }

    private static String first(String a, String b) {
        return a != null ? a : b;
    }
}
