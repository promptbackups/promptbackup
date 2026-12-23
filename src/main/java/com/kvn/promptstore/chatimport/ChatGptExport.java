package com.kvn.promptstore.chatimport;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.IntStream;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Turns one conversation of a ChatGPT download ({@code conversations.json} or {@code conversations-NNN.json}) into
 * exchanges. A conversation is a tree ({@code mapping}: id → {message, parent, children}); what the person saw is
 * the path from {@code current_node} back to the root. Hidden, system and tool messages, custom instructions,
 * reasoning and tool calls are left out. The format is not documented by OpenAI, so anything unexpected is skipped,
 * never fatal.
 *
 * <p>Messages point at pictures, voice clips and other files by the id ChatGPT gives them (see {@link ChatGptFiles}):
 * a picture shows where the message showed it, a voice clip beside the words it holds, other files are listed by
 * name; pictures ChatGPT made that only {@code library_files.json} lists go with the message that made them, else
 * with the exchange of their date. An exchange is written in three {@link Version}s: as imports wrote it before
 * pictures were kept, that text with the pictures found put in (what a chat imported before becomes), and in full.
 */
final class ChatGptExport {

    /** How an exchange is written. */
    enum Version {
        /** As imports wrote it before pictures were kept: a marker line where a message showed a picture, no more. */
        EARLIER,
        /** EARLIER with the pictures and voice clips kept put in: what a chat imported before becomes. */
        FILLED_IN,
        /** Everything: the pictures and voice clips kept, a marker line for a picture that wasn't, files by name. */
        FULL
    }

    enum Kind { PICTURE, VOICE }

    /**
     * A picture or voice clip a message points at: {@code id} the one ChatGPT gave it (null when the pointer is of
     * another kind, so it can't be found), {@code alt} its text alternative, {@code name} the file name people know it
     * by (null when there is none), {@code type} the media type the export gives it (null when none) and
     * {@code pointer} the pointer as the export writes it (null for a picture only the library lists).
     */
    record Media(Kind kind, String id, String alt, String name, String type, String pointer) {
    }

    static final String MADE = "Picture made by ChatGPT";
    static final String ADDED = "Picture you added";
    static final String SAID = "Your voice message";
    static final String SPOKEN = "ChatGPT's spoken answer";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private ChatGptExport() {
    }

    static boolean matches(JsonNode conversation) {
        return conversation != null && conversation.path("mapping").isObject();
    }

    /**
     * Tests only: the exchanges as text when none of the download's files is at hand (each picture a marker line). The
     * import uses {@link #read} and renders each exchange itself.
     */
    static List<ChatExchange> exchanges(JsonNode conversation) {
        return read(conversation, ChatGptFiles.NONE).stream().map(e -> e.render(Version.FULL, media -> null)).toList();
    }

    /** The exchanges of one conversation with the pictures, voice clips and files their messages point at. */
    static List<Exchange> read(JsonNode conversation, ChatGptFiles files) {
        JsonNode mapping = conversation.path("mapping");
        if (!mapping.isObject()) {
            return List.of();
        }
        String id = id(conversation);
        String title = text(conversation.get("title"));
        String defaultModel = text(conversation.get("default_model_slug"));
        Instant lastTime = time(conversation.get("create_time"));

        // pictures ChatGPT made that no message points at, by the message that made them
        Set<String> pointedAt = pointedAt(mapping);
        Map<String, List<ChatGptFiles.Generated>> byMessage = new LinkedHashMap<>();
        List<ChatGptFiles.Generated> byDate = new ArrayList<>();
        Set<String> onPath = new HashSet<>();
        List<JsonNode> path = visiblePath(mapping, text(conversation.get("current_node")));
        for (JsonNode node : path) {
            onPath.add(text(node.get("id")));
            onPath.add(text(node.path("message").get("id")));
        }
        Set<String> inMapping = null;
        for (ChatGptFiles.Generated made : files.generated(id)) {
            if (pointedAt.add(made.fileId())) { // once, even when listed twice
                if (made.messageId() != null && onPath.contains(made.messageId())) {
                    byMessage.computeIfAbsent(made.messageId(), m -> new ArrayList<>()).add(made);
                    continue;
                }
                if (made.messageId() != null) {
                    inMapping = inMapping != null ? inMapping : messageIds(mapping);
                    if (inMapping.contains(made.messageId())) {
                        continue; // made for an answer on a branch the chat doesn't show: as the chat isn't kept
                    }
                }
                byDate.add(made); // its message isn't in the download: placed by its date
            }
        }

        List<Exchange> exchanges = new ArrayList<>();
        Exchange turn = null;
        String toolPrompt = null; // what the picture tool was asked to draw, for its pictures' text alternative
        for (JsonNode node : path) {
            JsonNode message = node.get("message");
            String callPrompt = null;
            if (message != null && message.isObject() && !hidden(message)) {
                Instant at = time(message.get("create_time"));
                lastTime = at != null ? at : lastTime;
                String role = text(message.path("author").get("role"));
                String type = text(message.path("content").get("content_type"));
                boolean readable = "text".equals(type) || "multimodal_text".equals(type);
                if ("user".equals(role) && readable) {
                    Message prompt = message(message, false, true, files, null);
                    if (prompt.render(Version.EARLIER, null) != null) {
                        if (turn != null) {
                            exchanges.add(turn);
                        }
                        turn = new Exchange(id, title, defaultModel, prompt, lastTime);
                        toolPrompt = null;
                    }
                } else if (turn != null && "assistant".equals(role) && readable && toEveryone(message)) {
                    String channel = text(message.get("channel"));
                    Message answer = message(message, "commentary".equals(channel) || "analysis".equals(channel),
                            false, files, null);
                    if (answer.render(Version.FULL, media -> "shown") != null) {
                        turn.answer.add(answer);
                        String model = text(message.path("metadata").get("model_slug"));
                        turn.model = model != null ? model : turn.model;
                    }
                } else if (turn != null && "tool".equals(role)) {
                    for (JsonNode part : message.path("content").path("parts").values()) {
                        if (isImage(part)) { // e.g. a picture the assistant drew
                            turn.answer.add(new Message(List.of(new Shown(picture(part, Map.of(), toolPrompt,
                                    files, false), true)), false));
                        }
                    }
                    for (JsonNode result : message.path("metadata").path("aggregate_result").path("messages")
                            .values()) {
                        if ("image".equals(text(result.get("message_type")))) { // a chart the code drew
                            String pointer = text(result.get("image_url"));
                            String fileId = id(pointer);
                            turn.answer.add(new Message(List.of(new Shown(new Media(Kind.PICTURE, fileId, MADE,
                                    files.name(fileId), null, pointer), false)), false));
                        }
                    }
                } else if ("assistant".equals(role) && !toEveryone(message)) {
                    callPrompt = callPrompt(message);
                    toolPrompt = callPrompt != null ? callPrompt : toolPrompt;
                }
            }
            List<ChatGptFiles.Generated> made = new ArrayList<>();
            for (String key : new String[] {text(node.get("id")), text(node.path("message").get("id"))}) {
                List<ChatGptFiles.Generated> found = key == null ? null : byMessage.remove(key);
                if (found != null) {
                    made.addAll(found);
                }
            }
            for (ChatGptFiles.Generated g : made) {
                if (turn == null) {
                    byDate.add(g);
                } else {
                    turn.answer.add(new Message(List.of(new Shown(generated(g, callPrompt, files), false)), false));
                }
            }
        }
        if (turn != null) {
            exchanges.add(turn);
        }
        if (!exchanges.isEmpty()) {
            int[] places = placeByDate(exchanges.stream().map(e -> e.at).toList(),
                    byDate.stream().map(ChatGptFiles.Generated::createdAt).toList());
            for (int i = 0; i < byDate.size(); i++) {
                exchanges.get(places[i]).answer.add(new Message(List.of(new Shown(generated(byDate.get(i), null,
                        files), false)), false));
            }
        }
        return exchanges;
    }

    /** One question and everything the assistant showed in reply, its pictures and voice clips with it. */
    static final class Exchange {

        private final String conversationId;
        private final String title;
        private final String defaultModel;
        private final Message prompt;
        private final Instant at;
        private final List<Message> answer = new ArrayList<>();
        private String model;

        private Exchange(String conversationId, String title, String defaultModel, Message prompt, Instant at) {
            this.conversationId = conversationId;
            this.title = title;
            this.defaultModel = defaultModel;
            this.prompt = prompt;
            this.at = at;
        }

        /**
         * The exchange as text: {@code shown} gives the Markdown that shows a picture or voice clip that was kept,
         * null for one that wasn't. Commentary is the answer only when the earlier version has nothing else, in every
         * version, so a picture put into a chat never hides its words.
         */
        ChatExchange render(Version version, Function<Media, String> shown) {
            boolean commentaryOnly = answer.stream().noneMatch(m -> !m.side() && m.render(Version.EARLIER, shown) != null);
            List<String> texts = new ArrayList<>();
            for (Message m : answer) {
                String text = m.side() && !commentaryOnly ? null : m.render(version, shown);
                if (text != null) {
                    texts.add(text);
                }
            }
            String question = prompt.render(version, shown);
            return new ChatExchange(conversationId, title, question != null ? question
                    : prompt.render(Version.EARLIER, shown), texts.isEmpty() ? null : String.join("\n\n", texts),
                    model != null ? model : defaultModel, at);
        }

        /** When the question was asked; null when the download says no time. */
        Instant at() {
            return at;
        }

        /** True when a message points at a picture, a voice clip or another file. */
        boolean pointsAtFiles() {
            return pieces().anyMatch(p -> !(p instanceof Words));
        }

        /** Every picture and voice clip, in the order shown. */
        List<Media> media() {
            return pieces().filter(Shown.class::isInstance).map(p -> ((Shown) p).media()).toList();
        }

        private java.util.stream.Stream<Piece> pieces() {
            return java.util.stream.Stream.concat(java.util.stream.Stream.of(prompt), answer.stream())
                    .flatMap(m -> m.pieces().stream());
        }
    }

    /** A piece of a message: its words, a picture or voice clip, or the name of another file. */
    private sealed interface Piece permits Words, Shown, Listed {
    }

    private record Words(String text) implements Piece {
    }

    /** {@code marked}: a picture the message itself shows, for which imports have always written a marker line. */
    private record Shown(Media media, boolean marked) implements Piece {
    }

    private record Listed(String name) implements Piece {
    }

    /**
     * A message's pieces, joined by line breaks, and by a blank line around a picture or voice clip kept, so that it
     * is a paragraph of its own, drawn above or below the words and not beside them (a marker line stays where
     * imports have always written it); {@code side}: commentary, shown only when there's nothing else.
     */
    private record Message(List<Piece> pieces, boolean side) {

        /** The text, or null when there's nothing to show. */
        String render(Version version, Function<Media, String> shown) {
            StringBuilder joined = new StringBuilder();
            boolean any = false;
            boolean lastKept = false;
            for (Piece piece : pieces) {
                String text = switch (piece) {
                    case Words w -> w.text();
                    case Listed l -> version == Version.FULL ? ChatExchange.file(l.name()) : null;
                    case Shown s -> shown(s, version, shown);
                };
                if (text == null) {
                    continue;
                }
                boolean kept = piece instanceof Shown && !ChatExchange.IMAGE.equals(text);
                if (any) {
                    joined.append(kept || lastKept ? "\n\n" : "\n");
                }
                joined.append(text);
                any = true;
                lastKept = kept;
            }
            return joined.toString().isBlank() ? null : joined.toString();
        }

        private static String shown(Shown s, Version version, Function<Media, String> shown) {
            if (version == Version.EARLIER) {
                return s.marked() ? ChatExchange.IMAGE : null;
            }
            String markdown = shown == null ? null : shown.apply(s.media());
            if (markdown != null) {
                return markdown;
            }
            return s.media().kind() == Kind.PICTURE && (s.marked() || version == Version.FULL) ? ChatExchange.IMAGE
                    : null;
        }
    }

    /**
     * A user's or the assistant's message: strings as they are, pictures and voice clips where they are, what was
     * said in a voice chat; for the person's message ({@code listFiles}) the other files it carried, by name.
     */
    private static Message message(JsonNode message, boolean side, boolean listFiles, ChatGptFiles files,
            String toolPrompt) {
        boolean user = "user".equals(text(message.path("author").get("role")));
        JsonNode content = message.path("content");
        Map<String, JsonNode> attached = attachments(message);
        List<Piece> pieces = new ArrayList<>();
        Set<String> shown = new HashSet<>();
        JsonNode parts = content.get("parts");
        if (parts != null && parts.isArray()) {
            for (JsonNode part : parts.values()) {
                String type = text(part.get("content_type"));
                if (part.isString()) {
                    pieces.add(new Words(part.stringValue()));
                } else if (isImage(part)) {
                    Media picture = picture(part, attached, toolPrompt, files, user);
                    shown.add(picture.id());
                    pieces.add(new Shown(picture, true));
                } else if ("audio_transcription".equals(type) && text(part.get("text")) != null) {
                    pieces.add(new Words(text(part.get("text")))); // what was said in a voice chat
                } else if ("audio_asset_pointer".equals(type) || part.path("audio_asset_pointer").isObject()) {
                    JsonNode audio = "audio_asset_pointer".equals(type) ? part : part.get("audio_asset_pointer");
                    String pointer = text(audio.get("asset_pointer"));
                    String fileId = id(pointer);
                    shown.add(fileId);
                    pieces.add(new Shown(new Media(Kind.VOICE, fileId, user ? SAID : SPOKEN, name(fileId, attached,
                            files), type(fileId, attached), pointer), false));
                }
            }
        } else if (text(content.get("text")) != null) {
            pieces.add(new Words(text(content.get("text"))));
        }
        if (listFiles) {
            for (Map.Entry<String, JsonNode> file : attached.entrySet()) {
                if (!shown.contains(file.getKey())) {
                    pieces.add(new Listed(first(text(file.getValue().get("name")), files.name(file.getKey()))));
                }
            }
        }
        return new Message(pieces, side);
    }

    /** {@code byPerson}: in the person's message, so a picture without prompt or name is one they added. */
    private static Media picture(JsonNode part, Map<String, JsonNode> attached, String toolPrompt, ChatGptFiles files,
            boolean byPerson) {
        String pointer = text(part.get("asset_pointer"));
        String fileId = id(pointer);
        String name = name(fileId, attached, files);
        String prompt = first(text(part.path("metadata").path("dalle").get("prompt")),
                text(part.path("metadata").path("generation").get("prompt")));
        prompt = blank(prompt) ? toolPrompt : prompt;
        String alt = !blank(prompt) ? prompt : name != null ? name : byPerson ? ADDED : MADE;
        return new Media(Kind.PICTURE, fileId, alt, name, type(fileId, attached), pointer);
    }

    private static Media generated(ChatGptFiles.Generated g, String callPrompt, ChatGptFiles files) {
        String name = files.name(g.fileId());
        String alt = !blank(callPrompt) ? callPrompt : name != null ? name : MADE;
        return new Media(Kind.PICTURE, g.fileId(), alt, name, g.type(), null);
    }

    /** The name a message's attachments, else the download's lists, give the file; null if none. */
    private static String name(String fileId, Map<String, JsonNode> attached, ChatGptFiles files) {
        JsonNode attachment = fileId == null ? null : attached.get(fileId);
        String name = attachment == null ? null : text(attachment.get("name"));
        return !blank(name) ? name : files.name(fileId);
    }

    private static String type(String fileId, Map<String, JsonNode> attached) {
        JsonNode attachment = fileId == null ? null : attached.get(fileId);
        return attachment == null ? null : text(attachment.get("mime_type"));
    }

    /** The message's {@code metadata.attachments} by id, in their order. */
    private static Map<String, JsonNode> attachments(JsonNode message) {
        Map<String, JsonNode> attached = new LinkedHashMap<>();
        for (JsonNode a : message.path("metadata").path("attachments").values()) {
            String fileId = text(a.get("id"));
            if (fileId != null && !fileId.isEmpty()) {
                attached.putIfAbsent(fileId, a);
            }
        }
        return attached;
    }

    /** Every file id a message of the conversation points at, on any branch. */
    private static Set<String> pointedAt(JsonNode mapping) {
        Set<String> ids = new HashSet<>();
        for (JsonNode node : mapping.values()) {
            JsonNode message = node.path("message");
            for (JsonNode part : message.path("content").path("parts").values()) {
                ids.add(id(text(part.get("asset_pointer"))));
                ids.add(id(text(part.path("audio_asset_pointer").get("asset_pointer"))));
            }
            ids.addAll(attachments(message).keySet());
            for (JsonNode result : message.path("metadata").path("aggregate_result").path("messages").values()) {
                ids.add(id(text(result.get("image_url"))));
            }
        }
        ids.remove(null);
        return ids;
    }

    /**
     * For each time in {@code made}: the index of the exchange asked last, in the chat's order, at or before it; 0
     * when there is none (or no time). Both are sorted once and swept together, so thousands of pictures in a chat of
     * thousands of exchanges cost no more than sorting them.
     */
    static int[] placeByDate(List<Instant> asked, List<Instant> made) {
        Integer[] exchanges = IntStream.range(0, asked.size()).filter(i -> asked.get(i) != null)
                .boxed().sorted(Comparator.comparing(asked::get)).toArray(Integer[]::new);
        Integer[] pictures = IntStream.range(0, made.size()).filter(i -> made.get(i) != null)
                .boxed().sorted(Comparator.comparing(made::get)).toArray(Integer[]::new);
        int[] places = new int[made.size()];
        int next = 0;
        int last = -1; // the latest in the chat's order of the exchanges asked so far
        for (int picture : pictures) {
            while (next < exchanges.length && !asked.get(exchanges[next]).isAfter(made.get(picture))) {
                last = Math.max(last, exchanges[next++]);
            }
            places[picture] = Math.max(last, 0);
        }
        return places;
    }

    /** The id in a {@code sediment://} or {@code file-service://} pointer, exactly as written; null for others. */
    static String id(String pointer) {
        if (pointer == null) {
            return null;
        }
        for (String scheme : new String[] {"sediment://", "file-service://"}) {
            if (pointer.startsWith(scheme) && pointer.length() > scheme.length()) {
                return pointer.substring(scheme.length());
            }
        }
        return null;
    }

    /** The prompt in a call to a tool ({@code {"prompt": "…", "size": …}}), or null. */
    private static String callPrompt(JsonNode message) {
        JsonNode content = message.path("content");
        String payload = text(content.get("text"));
        JsonNode parts = content.get("parts");
        if (payload == null && parts != null && parts.isArray() && !parts.isEmpty()) {
            payload = text(parts.get(0));
        }
        if (payload == null || !payload.stripLeading().startsWith("{")) {
            return null;
        }
        try {
            String prompt = text(JSON.readTree(payload).get("prompt"));
            return blank(prompt) ? null : prompt;
        } catch (JacksonException e) {
            return null;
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

    /** The node reached from the root by the last child at every step; 2026 downloads list no children: by parent. */
    private static String lastLeaf(JsonNode mapping) {
        String root = null;
        Map<String, List<String>> byParent = new HashMap<>();
        for (Map.Entry<String, JsonNode> entry : mapping.properties()) {
            String parent = text(entry.getValue().get("parent"));
            if (parent == null) {
                root = root != null && text(mapping.path(root).get("parent")) == null ? root : entry.getKey();
            } else {
                byParent.computeIfAbsent(parent, p -> new ArrayList<>()).add(entry.getKey());
                if (root == null && !mapping.path(parent).isObject()) {
                    root = entry.getKey();
                }
            }
        }
        String id = root;
        Set<String> seen = new HashSet<>();
        while (id != null && seen.add(id)) {
            String next = null;
            JsonNode children = mapping.path(id).get("children");
            List<String> ids = new ArrayList<>();
            if (children != null && children.isArray() && !children.isEmpty()) {
                children.values().forEach(child -> ids.add(text(child)));
            } else {
                ids.addAll(byParent.getOrDefault(id, List.of()));
            }
            for (String childId : ids) {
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

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    /** The ids of every node and message of the mapping, on the path shown or not. */
    private static Set<String> messageIds(JsonNode mapping) {
        Set<String> ids = new HashSet<>();
        for (Map.Entry<String, JsonNode> node : mapping.properties()) {
            ids.add(node.getKey());
            String nodeId = text(node.getValue().get("id"));
            String messageId = text(node.getValue().path("message").get("id"));
            if (nodeId != null) {
                ids.add(nodeId);
            }
            if (messageId != null) {
                ids.add(messageId);
            }
        }
        return ids;
    }

    /** The conversation's id; null when it has none. */
    static String id(JsonNode conversation) {
        return first(text(conversation.get("conversation_id")), text(conversation.get("id")));
    }

    private static String first(String a, String b) {
        return a != null ? a : b;
    }
}
