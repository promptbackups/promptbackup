package com.kvn.promptstore.chatimport;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A chat an earlier import saved, when that import had only some of this exchange's pictures and voice clips (some parts
 * of a split download, or files ChatGPT left out): the saved text must be exactly what {@link ChatGptExport.Exchange}
 * renders with some of them shown, a marker line standing for a picture that wasn't and a voice clip simply not there.
 * Nothing else may differ, not a space or a line end. The exchange is then rendered with what the saved chat showed
 * and what this import keeps together.
 */
final class SplitChat {

    /** The most renderings tried for one saved chat before it is taken to be a different one. */
    private static final int MOST_TRIED = 10_000;

    /** Stands for the address of a file not decided yet; no stored text holds a NUL. */
    private static final String UNDECIDED = "\0";

    /** The address of a stored file where a chat shows it. */
    private static final Pattern ADDRESS = Pattern.compile("/api/attachments/[0-9a-f]{64}/[A-Za-z0-9._-]+(?=\\))");

    private final ChatGptExport.Exchange exchange;
    private final String savedPrompt;
    private final String savedResponse;
    private ChatGptExport.Version version;
    private int tried;
    /** The files of the exchange, in the order shown. */
    private final List<String> files = new ArrayList<>();
    /** The address of each file at hand. */
    private final Map<String, String> kept = new HashMap<>();
    /** The address decided for each file so far; null: not shown. */
    private final Map<String, String> chosen = new HashMap<>();

    private SplitChat(String savedPrompt, String savedResponse, ChatGptExport.Exchange exchange) {
        this.savedPrompt = savedPrompt;
        this.savedResponse = savedResponse;
        this.exchange = exchange;
    }

    /**
     * The exchange with everything the saved chat shows of it and everything {@code url} has ({@code url}: where a
     * picture or voice clip this import keeps is served, null for one it hasn't), in the version the saved chat is
     * written in; empty when the saved chat is no version of this exchange. Equal to the saved text when the saved chat
     * already holds all of them.
     */
    static Optional<ChatExchange> completed(String savedPrompt, String savedResponse, ChatGptExport.Exchange exchange,
            Function<ChatGptExport.Media, String> url) {
        SplitChat saved = new SplitChat(savedPrompt, Objects.requireNonNullElse(savedResponse, ""), exchange);
        Map<String, ChatGptExport.Media> byId = new LinkedHashMap<>();
        for (ChatGptExport.Media media : exchange.media()) {
            if (media.id() != null) {
                byId.putIfAbsent(media.id(), media);
            }
        }
        byId.forEach((id, media) -> {
            String at = url.apply(media);
            if (at != null) {
                saved.kept.put(id, at);
            }
            saved.files.add(id);
        });
        for (ChatGptExport.Version version : List.of(ChatGptExport.Version.FULL, ChatGptExport.Version.FILLED_IN)) {
            saved.version = version;
            saved.tried = 0;
            saved.chosen.clear();
            if (saved.decide(0)) {
                saved.chosen.putAll(saved.kept);
                return Optional.of(exchange.render(version, resolver(saved.chosen)));
            }
        }
        return Optional.empty();
    }

    /**
     * Decides the files from {@code next} on, so that the exchange renders as the saved chat; false when no way does.
     * Each decision is checked at once, against the text up to the next file still to decide.
     */
    private boolean decide(int next) {
        if (++tried > MOST_TRIED) {
            return false;
        }
        Map<String, String> trial = new HashMap<>(chosen);
        files.subList(next, files.size()).forEach(id -> trial.put(id, UNDECIDED));
        ChatExchange written = exchange.render(version, resolver(trial));
        String prompt = written.prompt();
        String response = Objects.requireNonNullElse(written.response(), "");
        int inPrompt = prompt.indexOf(UNDECIDED);
        int inResponse = response.indexOf(UNDECIDED);
        if (inPrompt < 0 && inResponse < 0) {
            if (next < files.size()) { // nothing left to see: these files are in no text of this version
                return decide(files.size());
            }
            return prompt.equals(savedPrompt) && response.equals(savedResponse);
        }
        if (inPrompt < 0 && !prompt.equals(savedPrompt)) {
            return false;
        }
        String now = inPrompt < 0 ? response : prompt;
        String saved = inPrompt < 0 ? savedResponse : savedPrompt;
        int at = inPrompt < 0 ? inResponse : inPrompt;
        if (!saved.startsWith(certain(now, at))) {
            return false;
        }
        // the saved chat can show this file only with the address written where this file's would be
        String own = kept.get(files.get(next));
        String there = saved.startsWith(now.substring(0, at)) ? address(saved, at, own) : null;
        // the address of a file at hand is another file's only when "not shown" won't do (two files of the same
        // bytes): else that picture would be put in once more
        boolean anothers = there != null && own == null && kept.containsValue(there);
        return there != null && !anothers && decideAfter(next, there)
                || decideAfter(next, null)
                || anothers && decideAfter(next, there);
    }

    /** Goes on with the file at {@code next} shown at {@code address}, or not shown (null). */
    private boolean decideAfter(int next, String address) {
        if (address != null) {
            chosen.put(files.get(next), address);
        }
        if (decide(next + 1)) {
            return true;
        }
        chosen.remove(files.get(next));
        return false;
    }

    /** The address written at {@code at} that a file may have there ({@code own}: a file at hand has only that). */
    private static String address(String saved, int at, String own) {
        if (own != null) {
            return saved.startsWith(own + ")", at) ? own : null;
        }
        Matcher m = ADDRESS.matcher(saved).region(at, saved.length());
        return m.lookingAt() ? m.group() : null;
    }

    /**
     * What of a text stays however the file whose address is at {@code undecided} is written: all before it and the
     * line breaks that lead to it.
     */
    private static String certain(String text, int undecided) {
        int end = text.lastIndexOf("![", undecided);
        while (end > 0 && text.charAt(end - 1) == '\n') {
            end--;
        }
        return text.substring(0, end);
    }

    private static Function<ChatGptExport.Media, String> resolver(Map<String, String> urls) {
        return media -> {
            String at = media.id() == null ? null : urls.get(media.id());
            return at == null ? null : markdown(media, at);
        };
    }

    /** How a picture or voice clip kept at {@code url} is written in a chat. */
    static String markdown(ChatGptExport.Media media, String url) {
        return "![" + ChatGptMedia.alt(media.alt()) + "](" + url + ")";
    }
}
