package com.kvn.promptstore.secret;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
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
 * its text: the same values are blanked out of them.
 */
@Service
public class SecretRedactor {

    private final SecretRepository repository;
    private final SecretService secrets;
    private final PromptService prompts;
    private final HighlightService highlights;

    SecretRedactor(SecretRepository repository, SecretService secrets, PromptService prompts,
            HighlightService highlights) {
        this.repository = repository;
        this.secrets = secrets;
        this.prompts = prompts;
        this.highlights = highlights;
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
                String original = inPrompt ? entry.prompt() : entry.response();
                if (s.end() <= original.length()
                        && Secrets.fingerprint(original.substring(s.start(), s.end())).equals(s.fingerprint())) {
                    (inPrompt ? prompt : response).replace(s.start(), s.end(), Secrets.replacement(s.kind()));
                    values.putIfAbsent(original.substring(s.start(), s.end()), Secrets.replacement(s.kind()));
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
}
