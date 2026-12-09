package com.kvn.promptstore.notebook;

import java.util.Locale;
import com.kvn.promptstore.web.BadRequestException;

/**
 * How a list of notes is ordered. EDITED is the usual one, kept as none: the last edited first, and the best match
 * first when searching for words. The others hold while searching too: NEWEST and OLDEST go by when a note was
 * written (editing it no longer moves it), TITLE by its title with the numbers in it in number order.
 */
public enum NoteOrder {
    EDITED(null),
    NEWEST("n.created_at desc, n.id desc"),
    OLDEST("n.created_at asc, n.id asc"),
    TITLE("n.title_key, lower(n.title), n.id");

    private final String sql;

    NoteOrder(String sql) {
        this.sql = sql;
    }

    /** The ORDER BY of a notes search (the note is {@code n}), or null for the usual order. */
    public String sql() {
        return sql;
    }

    public String value() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** A search's order: none is the usual one. */
    public static NoteOrder fromSearch(String value) {
        if (value == null || value.isBlank()) {
            return EDITED;
        }
        NoteOrder order = parse(value);
        if (order == null) {
            throw new BadRequestException("Unknown order \"" + value + "\" (use edited, newest, oldest or title)");
        }
        return order;
    }

    /** The order someone picks for a notebook. */
    public static NoteOrder fromChoice(String value) {
        if (value == null || value.isBlank()) {
            throw new BadRequestException("Pick an order: edited, newest, oldest or title");
        }
        NoteOrder order = parse(value);
        if (order == null) {
            throw new BadRequestException("The order must be edited, newest, oldest or title");
        }
        return order;
    }

    /** What the database keeps for an order read from a backup: null for the usual one and for one not known here. */
    public static String kept(String value) {
        NoteOrder order = value == null ? null : parse(value);
        return order == null || order == EDITED ? null : order.value();
    }

    /** The order a notebook shows, from what the database keeps (null: the usual one). */
    static String shown(String stored) {
        NoteOrder order = stored == null ? null : parse(stored);
        return (order == null ? EDITED : order).value();
    }

    private static NoteOrder parse(String value) {
        try {
            return valueOf(value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
