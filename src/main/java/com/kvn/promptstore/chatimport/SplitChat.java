package com.kvn.promptstore.chatimport;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a chat imported from parts of a split download shows, and which pictures and voice clips it still waits for, kept
 * with the chat ({@code prompt_entry.import_parts}). Parts chosen later are put in from this, so which file a picture in
 * the text is never has to be guessed. It only ever lets a chat be recognised or filled: a chat without it (saved from a
 * whole download, or restored from a backup) is at worst added again.
 *
 * @param shown   the Markdown the chat shows each file with, by the file's id, kept as written: a picture's text
 *                alternative can come from its file's name in the .zip, which only its own part gives
 * @param waiting the ids of the files it lacks because their part wasn't chosen
 */
record SplitChat(Map<String, String> shown, Set<String> waiting) {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** The chat as it reads now, the same chat as this upload leaves it, and what that one shows and waits for. */
    record Filled(ChatExchange before, ChatExchange after, SplitChat then) {
    }

    /**
     * What a chat saved now shows and waits for: {@code url} where a file this import keeps is served (null for one it
     * hasn't), {@code notChosen} true for a file that is only in a part not chosen.
     */
    static SplitChat of(ChatGptExport.Exchange exchange, Function<ChatGptExport.Media, String> url,
            Predicate<ChatGptExport.Media> notChosen) {
        Map<String, String> shown = new LinkedHashMap<>();
        Set<String> waiting = new LinkedHashSet<>();
        for (ChatGptExport.Media media : files(exchange)) {
            String at = url.apply(media);
            if (at != null) {
                shown.put(media.id(), ChatGptMedia.markdown(media, at));
            } else if (notChosen.test(media)) {
                waiting.add(media.id());
            }
        }
        return new SplitChat(shown, waiting);
    }

    static SplitChat read(String json) {
        return JSON.readValue(json, SplitChat.class);
    }

    String json() {
        return JSON.writeValueAsString(this);
    }

    /**
     * The saved chat that has this record, as this upload leaves it: with the files it was waiting for put in, or as it
     * is when the upload brings none and all it lacks of the chat is in parts not chosen. Empty when it is another chat:
     * its text is not this exchange with exactly these files shown (another turn, or one edited), or the upload has a
     * file it lacks and never waited for, such as one a newer download holds, or lacks one for another reason.
     */
    Optional<Filled> with(String prompt, String response, ChatGptExport.Exchange exchange,
            Function<ChatGptExport.Media, String> url, Predicate<ChatGptExport.Media> notChosen) {
        List<ChatGptExport.Media> files = files(exchange);
        Set<String> ids = files.stream().map(ChatGptExport.Media::id).collect(Collectors.toSet());
        if (!ids.containsAll(shown.keySet()) || !ids.containsAll(waiting)) {
            return Optional.empty();
        }
        for (ChatGptExport.Version version : List.of(ChatGptExport.Version.FULL, ChatGptExport.Version.FILLED_IN)) {
            ChatExchange before = written(exchange, version, shown);
            if (!before.prompt().equals(prompt)
                    || !Objects.requireNonNullElse(before.response(), "").equals(response)) {
                continue;
            }
            Map<String, String> more = new LinkedHashMap<>();
            boolean onlyUnchosenLacking = true;
            for (ChatGptExport.Media media : files) {
                String at = url.apply(media);
                String was = shown.get(media.id());
                if (at == null) {
                    onlyUnchosenLacking &= was == null || notChosen.test(media);
                } else if (was == null) {
                    more.put(media.id(), ChatGptMedia.markdown(media, at));
                } else if (!was.endsWith("(" + at + ")")) {
                    return Optional.empty(); // other bytes than the chat shows
                }
            }
            if (more.isEmpty()) {
                return onlyUnchosenLacking ? Optional.of(new Filled(before, before, this)) : Optional.empty();
            }
            if (!waiting.containsAll(more.keySet())) {
                return Optional.empty();
            }
            Map<String, String> all = new LinkedHashMap<>(shown);
            all.putAll(more);
            Set<String> left = new LinkedHashSet<>(waiting);
            left.removeAll(more.keySet());
            return Optional.of(new Filled(before, written(exchange, version, all), new SplitChat(all, left)));
        }
        return Optional.empty();
    }

    private static List<ChatGptExport.Media> files(ChatGptExport.Exchange exchange) {
        return exchange.media().stream().filter(media -> media.id() != null).toList();
    }

    private static ChatExchange written(ChatGptExport.Exchange exchange, ChatGptExport.Version version,
            Map<String, String> markdown) {
        return exchange.render(version, media -> media.id() == null ? null : markdown.get(media.id()));
    }
}
