package com.kvn.promptstore.search;

import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import com.kvn.promptstore.web.BadRequestException;

/**
 * What a chat can hold besides its words, for the "Contains" filter and the line on each card: code blocks (those of
 * the code library), the images, videos and audio clips stored in PromptBackup and shown inline, and highlights. The
 * ids are the API's words ({@code contains=code,image}); the order is the filters' and the card's.
 */
public enum ContentKind {
    CODE("code"), IMAGE("image"), VIDEO("video"), AUDIO("audio"), HIGHLIGHT("highlight");

    private static final String CHOICES = "code, image, video, audio or highlight";

    private final String id;

    ContentKind(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    /**
     * The kinds named in {@code values}: each value may hold several, comma-separated, in any case, and a plural
     * ("images") means the same. Blank parts are ignored; an unknown one is a 400 that lists the kinds.
     */
    public static Set<ContentKind> parse(Collection<String> values) {
        Set<ContentKind> kinds = EnumSet.noneOf(ContentKind.class);
        for (String part : parts(values)) {
            ContentKind kind = find(part);
            if (kind == null) {
                throw new BadRequestException("A chat cannot contain \"" + part + "\": use " + CHOICES);
            }
            kinds.add(kind);
        }
        return kinds;
    }

    /** Like {@link #parse} but leaves out what it doesn't know (a backup from a newer app may name more kinds). */
    public static Set<ContentKind> known(Collection<String> values) {
        Set<ContentKind> kinds = EnumSet.noneOf(ContentKind.class);
        for (String part : parts(values)) {
            ContentKind kind = find(part);
            if (kind != null) {
                kinds.add(kind);
            }
        }
        return kinds;
    }

    /** The ids of {@code kinds} in the filters' order. */
    public static List<String> ids(Set<ContentKind> kinds) {
        return kinds.isEmpty() ? List.of() : EnumSet.copyOf(kinds).stream().map(ContentKind::id).toList();
    }

    private static List<String> parts(Collection<String> values) {
        if (values == null) {
            return List.of();
        }
        return values.stream().filter(v -> v != null).flatMap(v -> java.util.Arrays.stream(v.split(",")))
                .map(String::strip).filter(p -> !p.isEmpty()).toList();
    }

    private static ContentKind find(String part) {
        String word = part.toLowerCase(Locale.ROOT);
        for (ContentKind kind : values()) {
            if (kind.id.equals(word) || (kind.id + "s").equals(word)) {
                return kind;
            }
        }
        return null;
    }
}
