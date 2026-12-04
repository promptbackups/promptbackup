package com.kvn.promptstore.code;

import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.kvn.promptstore.web.NotFoundException;

/**
 * The code library: every fenced code block of the saved answers, kept in step with them. Saving or editing an answer
 * reads its blocks in the same transaction; answers saved before the library existed or restored from a backup are
 * read by {@link CodeBackfill}. Everything happens on this PC.
 */
@Service
public class CodeService {

    /** How much of a block the list shows; the whole block is one call away. */
    public static final int LIST_CHARS = 20_000;
    static final int QUESTION_CHARS = 160;

    private final CodeRepository repository;

    CodeService(CodeRepository repository) {
        this.repository = repository;
    }

    /** Reads the answer's code blocks again; part of the caller's transaction (saving or editing the answer). */
    @Transactional
    public void index(long promptId, String response) {
        repository.replace(promptId, CodeBlocks.extract(response));
        repository.markRead(promptId, CodeBlocks.VERSION);
    }

    /**
     * Reads up to {@code limit} answers the current extractor hasn't seen; an answer edited meanwhile is left to the
     * edit, which reads it itself.
     *
     * @return how many answers were looked at
     */
    @Transactional
    public int indexPending(int limit) {
        List<CodeRepository.Pending> rows = repository.pending(CodeBlocks.VERSION, limit);
        for (CodeRepository.Pending row : rows) {
            if (repository.claim(row.id(), row.hash(), CodeBlocks.VERSION)) {
                repository.replace(row.id(), CodeBlocks.extract(row.response()));
            }
        }
        return rows.size();
    }

    @Transactional(readOnly = true)
    public CodePage search(CodeQuery query) {
        long start = System.nanoTime();
        List<CodeSnippet> items = repository.search(query, LIST_CHARS);
        long total = items.size() < query.size() && (query.page() == 0 || !items.isEmpty())
                ? query.offset() + items.size() : repository.count(query);
        return new CodePage(items, total, query.page(), query.size(), (System.nanoTime() - start) / 1_000_000,
                repository.languages(query), repository.pendingCount(CodeBlocks.VERSION));
    }

    public CodeBlock get(long id) {
        return repository.findById(id).orElseThrow(() -> new NotFoundException(
                "Code block #" + id + " doesn't exist; its answer may have been edited or deleted"));
    }
}
