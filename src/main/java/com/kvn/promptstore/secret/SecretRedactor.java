package com.kvn.promptstore.secret;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import com.kvn.promptstore.highlight.HighlightService;
import com.kvn.promptstore.prompt.PromptEntry;
import com.kvn.promptstore.prompt.PromptInput;
import com.kvn.promptstore.prompt.PromptService;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.ConflictException;
import com.kvn.promptstore.web.NotFoundException;

/**
 * Blanks out keys and passwords: each value becomes a note like {@code [OpenAI API key removed]} and the rest of the
 * text stays exactly as it was. Each chat is changed as an ordinary edit (its own transaction: tags, code library and
 * this check follow), so one that can't be changed doesn't stop the others. A finding whose text no longer matches
 * (the chat changed since it was checked) is skipped and the chat checked again. The chat's highlights hold copies of
 * its text: the same values are blanked out of them. Nothing else is rewritten: other copies of a value stay, and on
 * the desktop Sync to cloud masks them in what it sends, where the value can be told from ordinary text
 * ({@link BlankedMemory}).
 */
@Service
public class SecretRedactor {

    private final SecretRepository repository;
    private final SecretService secrets;
    private final PromptService prompts;
    private final HighlightService highlights;
    /** On the desktop, what Sync to cloud keeps of the values blanked out, to mask their other copies. */
    private final ObjectProvider<BlankedMemory> memory;

    SecretRedactor(SecretRepository repository, SecretService secrets, PromptService prompts,
            HighlightService highlights, ObjectProvider<BlankedMemory> memory) {
        this.repository = repository;
        this.secrets = secrets;
        this.prompts = prompts;
        this.highlights = highlights;
        this.memory = memory;
    }

    public SecretList.Redacted redact(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            throw new BadRequestException("Choose at least one key or password to blank out");
        }
        if (ids.size() > SecretService.LIST_MAX) {
            throw new BadRequestException("Blank out at most " + SecretService.LIST_MAX + " at a time");
        }
        LinkedHashSet<Long> wanted = new LinkedHashSet<>(ids);
        List<SecretRepository.Stored> found = repository.find(wanted);
        Map<Long, List<SecretRepository.Stored>> byChat = new LinkedHashMap<>();
        found.forEach(s -> byChat.computeIfAbsent(s.promptId(), k -> new java.util.ArrayList<>()).add(s));

        // kept before any chat changes: a sync that reads a chat already blanked then masks the other copies too
        memory.ifAvailable(kept -> kept.keep(values(byChat)));

        int removed = 0;
        int answers = 0;
        int skipped = wanted.size() - found.size(); // already gone
        for (Map.Entry<Long, List<SecretRepository.Stored>> chat : byChat.entrySet()) {
            PromptEntry entry;
            try {
                entry = prompts.get(chat.getKey());
            } catch (NotFoundException e) {
                skipped += chat.getValue().size();
                continue;
            }
            StringBuilder prompt = new StringBuilder(entry.prompt());
            StringBuilder response = new StringBuilder(entry.response());
            boolean promptChanged = false;
            boolean responseChanged = false;
            int done = 0;
            Map<String, String> values = new LinkedHashMap<>(); // each value blanked out, and what replaced it
            // from the end of each text, so the positions still to replace stay right
            List<SecretRepository.Stored> last = chat.getValue().stream()
                    .sorted(Comparator.comparingInt(SecretRepository.Stored::start).reversed()).toList();
            for (SecretRepository.Stored s : last) {
                boolean inPrompt = s.field().equals("prompt");
                String value = value(entry, s);
                if (value != null) {
                    (inPrompt ? prompt : response).replace(s.start(), s.end(), Secrets.replacement(s.kind()));
                    values.putIfAbsent(value, Secrets.replacement(s.kind()));
                    promptChanged |= inPrompt;
                    responseChanged |= !inPrompt;
                    done++;
                } else {
                    skipped++;
                }
            }
            if (done == 0) {
                secrets.index(entry.id(), entry.prompt(), entry.response()); // so the list shows it where it is now
                continue;
            }
            try {
                prompts.update(entry.id(), new PromptInput(null, null, promptChanged ? prompt.toString() : null,
                        responseChanged ? response.toString() : null, null, null, null, null, null, null, null));
                highlights.blankOut(entry.id(), values);
                removed += done;
                answers++;
            } catch (ConflictException | NotFoundException e) {
                skipped += done; // the same chat, blanked out, is already saved in its workspace; or it was deleted
            }
        }
        return new SecretList.Redacted(removed, answers, skipped);
    }

    /** The values these findings still point at. */
    private List<String> values(Map<Long, List<SecretRepository.Stored>> byChat) {
        LinkedHashSet<String> values = new LinkedHashSet<>();
        byChat.forEach((id, stored) -> {
            try {
                PromptEntry entry = prompts.get(id);
                stored.stream().map(s -> value(entry, s)).filter(Objects::nonNull).forEach(values::add);
            } catch (NotFoundException e) {
                // deleted meanwhile: nothing of it to keep
            }
        });
        return List.copyOf(values);
    }

    /** What the finding points at; null when the chat has changed since it was checked. */
    private static String value(PromptEntry entry, SecretRepository.Stored s) {
        String original = s.field().equals("prompt") ? entry.prompt() : entry.response();
        if (s.end() > original.length()) {
            return null;
        }
        String value = original.substring(s.start(), s.end());
        return Secrets.fingerprint(value).equals(s.fingerprint()) ? value : null;
    }
}
