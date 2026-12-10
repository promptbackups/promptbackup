package com.kvn.promptstore.conversation;

import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.kvn.promptstore.search.SearchCriteria;
import com.kvn.promptstore.support.SearchTerms;
import com.kvn.promptstore.web.BadRequestException;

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
        NAME("pb_natural_key(left(coalesce(g.title, f.prompt), 200)), g.last_at desc, g.last_id desc");

        final String sql;

        Order(String sql) {
            this.sql = sql;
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
                    + "last used first), started (the newest first), questions (the most first) or name");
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
     * The conversations pinned to the top (each once: a conversation, a session as it reads, or a chat alone), the
     * newest pin first, at most {@value #PINNED_MOST}.
     */
    @Transactional(readOnly = true)
    public ConversationPage.Pinned pinned() {
        List<ConversationRepository.Row> rows = repository.pinned(PINNED_MOST);
        return new ConversationPage.Pinned(rows.stream().map(ConversationRepository.Row::item).toList(),
                rows.isEmpty() ? 0 : rows.getFirst().total());
    }
}
