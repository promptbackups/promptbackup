package com.kvn.promptstore.airead;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import com.kvn.promptstore.search.SearchCriteria;
import com.kvn.promptstore.support.SearchTerms;
import com.kvn.promptstore.web.BadRequestException;

/**
 * What AI tools read: each search or read an AI tool makes through PromptBackup's MCP tools is noted down, so its user
 * can see when, which tool, what it asked and which chats and notes it was given. Saving and changing are not reads,
 * but a tick an AI tool makes on a checklist (tick_checklist_item) is listed too, as the answer it ticked. The list stays on this computer, is never in a backup, and keeps {@value #KEEP_DAYS} days ({@link AiReadPurge}).
 */
@Service
public class AiReadService {

    private static final Logger log = LoggerFactory.getLogger(AiReadService.class);

    /** The key of how the AI tool called itself in an MCP request's context. */
    public static final String USER_AGENT = "userAgent";
    /** How long the list keeps a read. */
    public static final int KEEP_DAYS = 30;
    /** The most reads the list keeps, however busy the AI tools were. */
    static final int MAX_ROWS = 50_000;
    /** The most characters of one thing an AI tool asked that the list keeps. */
    static final int MAX_ASKED = 300;
    /** The most characters of how an AI tool called itself that the list keeps. */
    static final int MAX_USER_AGENT = 200;
    /** The most characters of a chat's question the list shows. */
    static final int PREVIEW = 300;
    static final int DEFAULT_SIZE = 20;
    static final int MAX_SIZE = 100;
    /** The kinds of marks, as a read counts them, in the order the page names them: plain highlights last. */
    static final List<String> MARK_KINDS = List.of("decision", "question", "dead_end", "highlight");

    public record Page(List<AiRead> items, long total, int page, int size, int keepDays) {
    }

    public record Summary(long count, int keepDays) {
    }

    public record Cleared(int cleared) {
    }

    private final AiReadRepository repository;
    private final JsonMapper json;

    AiReadService(AiReadRepository repository, JsonMapper json) {
        this.repository = repository;
        this.json = json;
    }

    /**
     * Notes down that an AI tool read something: how it called itself, the MCP tool, what it asked, how many there
     * were, the chats and notes it was given (each once, in that order) and how many of their marks went along, by
     * kind ({@code "highlight"} for a plain one). It never fails the AI tool's call: a read that can't be noted down is
     * logged and goes unlisted.
     */
    public void record(String userAgent, String tool, Map<String, Object> asked, long found, List<Long> chats,
            List<Long> notes, Map<String, Integer> marks) {
        try {
            String agent = userAgent == null || userAgent.isBlank() ? null : cut(userAgent.strip(), MAX_USER_AGENT);
            Map<String, Object> kept = new LinkedHashMap<>();
            asked.forEach((key, value) -> kept.put(key, shorten(value)));
            repository.insert(tool, AiClients.name(agent), agent, json.writeValueAsString(kept),
                    (int) Math.min(found, Integer.MAX_VALUE), once(chats), once(notes),
                    json.writeValueAsString(marks == null ? Map.of() : marks));
        } catch (RuntimeException e) {
            log.warn("Could not note down that an AI tool used {}: {}", tool, e.getMessage());
        }
    }

    /** How many marks of each kind went along with a read, in the order the page names them (none: left out). */
    private Map<String, Integer> marks(String stored) {
        JsonNode counts = json.readTree(stored);
        Map<String, Integer> marks = new LinkedHashMap<>();
        for (String kind : MARK_KINDS) {
            int given = counts.path(kind).asInt(0);
            if (given > 0) {
                marks.put(kind, given);
            }
        }
        return marks;
    }

    private static List<Long> once(List<Long> ids) {
        return ids == null ? List.of() : List.copyOf(new LinkedHashSet<>(ids.stream().filter(Objects::nonNull)
                .toList()));
    }

    private static Object shorten(Object value) {
        if (value instanceof String text) {
            return cut(text, MAX_ASKED);
        }
        if (value instanceof List<?> items) {
            return items.stream().map(AiReadService::shorten).toList();
        }
        return value;
    }

    private static String cut(String text, int most) {
        return text.length() > most ? text.substring(0, most) + "…" : text;
    }

    /** A page of the reads with every word of {@code q} in the tool's name, how it called itself or what it asked. */
    @Transactional(readOnly = true)
    public Page list(String q, Integer page, Integer size) {
        if (q != null && q.length() > SearchCriteria.MAX_QUERY) {
            throw new BadRequestException("The search text is too long (" + q.length() + " characters): use at most "
                    + SearchCriteria.MAX_QUERY + ". A word of what the AI tool asked, or its name, is enough.");
        }
        List<String> terms = SearchTerms.of(q);
        int number = page == null ? 0 : Math.max(0, page);
        int pageSize = size == null || size <= 0 ? DEFAULT_SIZE : Math.min(size, MAX_SIZE);
        long total = repository.count(terms);
        List<AiReadRepository.Row> rows = total == 0 ? List.of()
                : repository.page(terms, pageSize, (long) number * pageSize);
        Set<Long> chatIds = new LinkedHashSet<>();
        Set<Long> noteIds = new LinkedHashSet<>();
        rows.forEach(r -> {
            chatIds.addAll(r.chatIds());
            noteIds.addAll(r.noteIds());
        });
        Map<Long, AiRead.Chat> chats = chatIds.isEmpty() ? Map.of() : repository.chats(chatIds, PREVIEW);
        Map<Long, AiRead.Note> notes = noteIds.isEmpty() ? Map.of() : repository.notes(noteIds);
        List<AiRead> items = new ArrayList<>();
        for (AiReadRepository.Row r : rows) {
            List<AiRead.Chat> here = r.chatIds().stream().map(chats::get).filter(Objects::nonNull).toList();
            List<AiRead.Note> kept = r.noteIds().stream().map(notes::get).filter(Objects::nonNull).toList();
            int given = r.chatIds().size() + r.noteIds().size();
            items.add(new AiRead(r.id(), r.readAt(), r.tool(), r.client(), r.userAgent(), json.readTree(r.asked()),
                    r.found(), given, given - here.size() - kept.size(), here, kept, marks(r.marks())));
        }
        return new Page(items, total, number, pageSize, KEEP_DAYS);
    }

    @Transactional(readOnly = true)
    public Summary summary() {
        return new Summary(repository.count(List.of()), KEEP_DAYS);
    }

    /** Empties the list: the chats and notes stay as they are. */
    @Transactional
    public Cleared clear() {
        return new Cleared(repository.clear());
    }

    /** Drops the reads older than {@value #KEEP_DAYS} days, and the oldest past {@value #MAX_ROWS}; how many went. */
    @Transactional
    public int prune() {
        return repository.dropOlderThan(KEEP_DAYS) + repository.keepNewest(MAX_ROWS);
    }
}
