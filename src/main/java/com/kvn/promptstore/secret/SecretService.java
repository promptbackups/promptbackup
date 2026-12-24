package com.kvn.promptstore.secret;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.kvn.promptstore.web.NotFoundException;

/**
 * The "Keys and passwords" check, kept in step with the saved chats: saving or editing an exchange checks it in the same
 * transaction; exchanges saved before the check existed or restored from a backup are checked by
 * {@link SecretBackfill}. Everything happens on this PC, and the list never carries a value itself.
 */
@Service
public class SecretService {

    /** The most findings one list shows, and the most one request blanks out. */
    public static final int LIST_MAX = 500;
    /** How much of the question the list shows. */
    static final int QUESTION_CHARS = 160;

    private final SecretRepository repository;

    SecretService(SecretRepository repository) {
        this.repository = repository;
    }

    /** Checks the exchange again; part of the caller's transaction (saving or editing it). */
    @Transactional
    public void index(long promptId, String prompt, String response) {
        repository.replace(promptId, rows(prompt, response));
        repository.markChecked(promptId, Secrets.VERSION);
    }

    /**
     * Checks up to {@code limit} exchanges the current detector hasn't seen; one edited meanwhile is left to the edit,
     * which checks it itself.
     *
     * @return how many exchanges were looked at
     */
    @Transactional
    public int indexPending(int limit) {
        List<SecretRepository.Pending> rows = repository.pending(Secrets.VERSION, limit);
        for (SecretRepository.Pending row : rows) {
            if (repository.claim(row.id(), row.hash(), Secrets.VERSION)) {
                repository.replace(row.id(), rows(row.prompt(), row.response()));
            }
        }
        return rows.size();
    }

    /** What is stored for one exchange: everything found (values marked "not a secret" are left out when listed). */
    static List<SecretRepository.Row> rows(String prompt, String response) {
        List<Secrets.Finding> inPrompt = Secrets.find(prompt);
        List<Secrets.Finding> inResponse = Secrets.find(response);
        if (inPrompt.isEmpty() && inResponse.isEmpty()) {
            return List.of();
        }
        String question = question(prompt, inPrompt);
        List<SecretRepository.Row> rows = new ArrayList<>();
        add(rows, "prompt", prompt, inPrompt, question);
        add(rows, "response", response, inResponse, question);
        return rows;
    }

    private static void add(List<SecretRepository.Row> rows, String field, String text, List<Secrets.Finding> found,
            String question) {
        for (Secrets.Finding f : found) {
            String value = text.substring(f.start(), f.end());
            String fingerprint = Secrets.fingerprint(value);
            Secrets.Around around = Secrets.around(text, found, f);
            rows.add(new SecretRepository.Row(field, f.kind(), f.start(), f.end(), Secrets.hint(f.kind(), value),
                    around.before(), around.after(), question, fingerprint, BlankedMask.keeps(value)));
        }
    }

    /** The question's first line with text on it, every secret masked, at most {@link #QUESTION_CHARS} characters. */
    static String question(String prompt, List<Secrets.Finding> found) {
        int from = 0;
        while (from < prompt.length()) {
            int to = prompt.indexOf('\n', from);
            if (to < 0) {
                to = prompt.length();
            }
            int start = from;
            while (start < to && Character.isWhitespace(prompt.charAt(start))) {
                start++;
            }
            if (start < to) {
                // copy no more of a long line than can be shown (two code units per character at most)
                int end = Math.min(to, start + 2 * QUESTION_CHARS + 2);
                if (end < to && Character.isHighSurrogate(prompt.charAt(end - 1))) {
                    end--;
                }
                String line = Secrets.masked(prompt, found, start, end).strip();
                boolean more = end < to;
                if (line.codePointCount(0, line.length()) > QUESTION_CHARS) {
                    line = line.substring(0, line.offsetByCodePoints(0, QUESTION_CHARS));
                    more = true;
                }
                return more ? line + "…" : line;
            }
            from = to + 1;
        }
        return "";
    }

    @Transactional(readOnly = true)
    public SecretList list(Long workspaceId) {
        long[] counts = repository.count(workspaceId);
        return new SecretList(repository.list(workspaceId, LIST_MAX), counts[0], counts[1],
                repository.pendingCount(Secrets.VERSION));
    }

    @Transactional(readOnly = true)
    public SecretList.Summary summary() {
        long[] counts = repository.count(null);
        return new SecretList.Summary(counts[0], counts[1], repository.pendingCount(Secrets.VERSION));
    }

    /**
     * "Not a secret": the value is remembered by its fingerprint and no longer listed in any chat, now or later.
     *
     * @return in how many places it was found (the findings the list now leaves out)
     */
    @Transactional
    public int ignore(long id) {
        SecretRepository.Stored stored = stored(id);
        repository.ignore(stored.fingerprint(), stored.kind());
        return repository.countByFingerprint(stored.fingerprint());
    }

    /**
     * Undoes "not a secret": the value is listed again wherever it is.
     *
     * @return in how many places it is listed again
     */
    @Transactional
    public int unignore(long id) {
        SecretRepository.Stored stored = stored(id);
        repository.unignore(stored.fingerprint());
        return repository.countByFingerprint(stored.fingerprint());
    }

    private SecretRepository.Stored stored(long id) {
        return repository.find(id).orElseThrow(() -> new NotFoundException(
                "Finding #" + id + " doesn't exist; its chat may have been edited, blanked out or deleted"));
    }
}
