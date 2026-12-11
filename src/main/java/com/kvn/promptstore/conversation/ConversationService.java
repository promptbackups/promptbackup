package com.kvn.promptstore.conversation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.kvn.promptstore.search.SearchCriteria;
import com.kvn.promptstore.support.SearchTerms;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.ConflictException;
import com.kvn.promptstore.web.NotFoundException;

/**
 * The conversations list: a whole history seen the way people know it from an AI tool's sidebar, one entry per
 * conversation with its name, its size and when it was used, instead of one card per question.
 */
@Service
public class ConversationService {

    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 100;
    /** How much of a conversation's first question the list shows (characters as people count them). */
    public static final int QUESTION_PREVIEW = 200;
    /** The most conversations pinned to the top that the sidebar lists. */
    public static final int PINNED_MOST = 100;
    /** The most conversations one order of the Pinned list may name. */
    public static final int ORDER_MOST = 1000;

    /** The orders the list can be in; the first is the one used when none is asked for. */
    enum Order {
        /** The last used first. */
        RECENT("g.last_at desc, g.last_id desc"),
        /** The newest first. */
        STARTED("g.started_at desc, g.first_id desc"),
        /** The most questions first. */
        QUESTIONS("g.questions desc, g.last_at desc, g.last_id desc"),
        /**
         * By name in any case, the numbers in it in number order ("part 2" before "part 10"); one without a name by
         * its first question (its first 200 characters).
         */
        NAME("pb_natural_key(left(coalesce(g.title, f.prompt), 200)), g.last_at desc, g.last_id desc"),
        /**
         * The most space first: the bytes of its questions and answers plus the stored files its chats show, each
         * file once; the one used last first when two take the same.
         */
        LARGEST("g.text_bytes + coalesce(fl.bytes, 0) desc, g.last_at desc, g.last_id desc", true);

        final String sql;
        /** Whether the list works out the space each conversation takes (only Largest first needs it). */
        final boolean sized;

        Order(String sql) {
            this(sql, false);
        }

        Order(String sql, boolean sized) {
            this.sql = sql;
            this.sized = sized;
        }

        static Order of(String value) {
            if (value == null || value.isBlank()) {
                return RECENT;
            }
            for (Order order : values()) {
                if (order.name().equalsIgnoreCase(value.strip())) {
                    return order;
                }
            }
            throw new BadRequestException("The conversations can't be sorted by \"" + value + "\": use recent (the "
                    + "last used first), started (the newest first), questions (the most first), name or largest (the "
                    + "most space first)");
        }
    }

    private final ConversationRepository repository;

    ConversationService(ConversationRepository repository) {
        this.repository = repository;
    }

    /**
     * One page of every conversation and session (those of one workspace when {@code workspaceId} is set) that has
     * each word or "quoted phrase" of {@code q} in its name or its first question, in any case.
     */
    @Transactional(readOnly = true)
    public ConversationPage list(String q, Long workspaceId, String sort, Integer page, Integer size) {
        return list(q, workspaceId, sort, page, size, false);
    }

    /** As {@link #list}; {@code aiTools}: the list an AI tool reads, the workspaces hidden from it left out. */
    @Transactional(readOnly = true)
    public ConversationPage list(String q, Long workspaceId, String sort, Integer page, Integer size, boolean aiTools) {
        String text = q == null ? "" : q;
        if (text.length() > SearchCriteria.MAX_QUERY) {
            throw new BadRequestException("The search text is too long (" + text.length() + " characters): use at most "
                    + SearchCriteria.MAX_QUERY + ". A few words of a conversation's name or its first question are "
                    + "enough to find it.");
        }
        Order order = Order.of(sort);
        List<String> terms = SearchTerms.of(text);
        int pageNumber = page == null ? 0 : Math.max(0, page);
        int pageSize = size == null || size <= 0 ? DEFAULT_SIZE : Math.min(size, MAX_SIZE);
        long offset = (long) pageNumber * pageSize;
        List<ConversationRepository.Row> rows = repository.page(workspaceId, terms, order, pageSize, offset, aiTools);
        long total = !rows.isEmpty() ? rows.getFirst().total()
                : offset == 0 ? 0
                        : repository.page(workspaceId, terms, order, 1, 0, aiTools).stream()
                                .mapToLong(ConversationRepository.Row::total).findFirst().orElse(0);
        return new ConversationPage(rows.stream().map(ConversationRepository.Row::item).toList(), total, pageNumber,
                pageSize);
    }

    /**
     * The conversations pinned to the top (each once: a conversation, a session as it reads, or a chat alone), in
     * their order (the one their user set, a new pin on top; else the newest pin first), at most
     * {@value #PINNED_MOST}.
     */
    @Transactional(readOnly = true)
    public ConversationPage.Pinned pinned() {
        List<ConversationRepository.Row> rows = repository.pinned(PINNED_MOST);
        return new ConversationPage.Pinned(rows.stream().map(ConversationRepository.Row::item).toList(),
                rows.isEmpty() ? 0 : rows.getFirst().total());
    }

    /** What setting the order of the Pinned list did: how many pinned conversations it holds. */
    public record PinnedOrder(long total) {
    }

    /**
     * Puts the pinned conversations in this order, each named by any chat of it (a chat saved into it after it was
     * pinned too); the pinned ones not named follow, in the order they were in. The Pinned list and the conversations
     * list show them so until a new pin goes on top, one is unpinned, or {@link #newestPinFirst} takes the order away.
     * Not an edit. A chat that isn't here: 404; one not in a pinned conversation (unpinned meanwhile): 409; a
     * conversation named twice, none or more than {@value #ORDER_MOST}: 400.
     */
    @Transactional
    public PinnedOrder orderPinned(List<Long> order) {
        if (order == null || order.isEmpty()) {
            throw new BadRequestException("Name the pinned conversations in the order you want them: a chat of each");
        }
        if (order.size() > ORDER_MOST) {
            throw new BadRequestException("An order names at most " + ORDER_MOST + " pinned conversations");
        }
        List<List<Long>> pinned = repository.pinnedChats();
        Map<Long, Integer> conversationOf = new HashMap<>();
        for (int i = 0; i < pinned.size(); i++) {
            for (Long id : pinned.get(i)) {
                conversationOf.put(id, i);
            }
        }
        List<Integer> placed = new ArrayList<>();
        Set<Integer> named = new HashSet<>();
        for (Long id : order) {
            if (id == null) {
                throw new BadRequestException("An order names chats by their ids: one is missing");
            }
            Integer at = conversationOf.get(id);
            if (at == null) {
                if (!repository.chatExists(id)) {
                    throw new NotFoundException("Prompt #" + id + " doesn't exist; it may have been deleted");
                }
                throw new ConflictException("Prompt #" + id + " isn't in a pinned conversation (any more): load the"
                        + " Pinned list again");
            }
            if (!named.add(at)) {
                throw new BadRequestException("Prompt #" + id + " is in a conversation the order already names: name"
                        + " each pinned conversation once");
            }
            placed.add(at);
        }
        for (int i = 0; i < pinned.size(); i++) {
            if (!named.contains(i)) {
                placed.add(i);
            }
        }
        List<Long> ids = new ArrayList<>();
        List<Long> places = new ArrayList<>();
        for (int place = 0; place < placed.size(); place++) {
            for (Long id : pinned.get(placed.get(place))) {
                ids.add(id);
                places.add(place + 1L);
            }
        }
        repository.placePinned(ids, places);
        return new PinnedOrder(pinned.size());
    }

    /**
     * Takes the order of the Pinned list away: it goes back to the newest pin first (a new pin still goes on top, and
     * an order can be set again). Again is fine.
     */
    @Transactional
    public PinnedOrder newestPinFirst() {
        repository.clearPinPlaces();
        return new PinnedOrder(repository.pinnedChats().size());
    }
}
