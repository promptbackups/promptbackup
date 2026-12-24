package com.kvn.promptstore.secret;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 *
 * <p>A value is often recognised only by what stands beside it, such as {@code password=}. Once that place is blanked
 * out, nothing says what its other copies are, and they would leave this PC as they are (sync). So they go too: in the
 * rest of the chat, in the other chats of its conversation and in the conversation's name, for the values that
 * {@link Secrets#copiedWhenBlankedOut} takes.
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

    /**
     * What to blank out in one conversation, or in a chat that belongs to none ({@code conversationId} null): the chosen
     * findings of each chat, and the values whose other copies go too.
     */
    private record Conversation(long workspaceId, String conversationId,
            Map<Long, List<SecretRepository.Stored>> chosen, Map<String, String> copied) {
    }

    /** How it went, added up over the chats. */
    private static final class Count {
        int removed;
        int answers;
        int skipped;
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
        Count count = new Count();
        count.skipped = wanted.size() - found.size(); // already gone
        for (Conversation conversation : conversations(found, count)) {
            blankOut(conversation, count);
        }
        return new SecretList.Redacted(count.removed, count.answers, count.skipped);
    }

    /** The findings that still match their text, by conversation, read before anything is changed. */
    private Iterable<Conversation> conversations(List<SecretRepository.Stored> found, Count count) {
        Map<Long, List<SecretRepository.Stored>> byChat = new LinkedHashMap<>();
        found.forEach(s -> byChat.computeIfAbsent(s.promptId(), k -> new ArrayList<>()).add(s));
        Map<Object, Conversation> conversations = new LinkedHashMap<>();
        for (Map.Entry<Long, List<SecretRepository.Stored>> chat : byChat.entrySet()) {
            PromptEntry entry;
            try {
                entry = prompts.get(chat.getKey());
            } catch (NotFoundException e) {
                count.skipped += chat.getValue().size();
                continue;
            }
            List<SecretRepository.Stored> matching = chat.getValue().stream().filter(s -> value(entry, s) != null)
                    .toList();
            count.skipped += chat.getValue().size() - matching.size();
            if (matching.isEmpty()) {
                secrets.index(entry.id(), entry.prompt(), entry.response()); // so the list shows it where it is now
                continue;
            }
            Object key = entry.conversationId() == null ? entry.id()
                    : List.of(entry.workspaceId(), entry.conversationId());
            Conversation conversation = conversations.computeIfAbsent(key, k -> new Conversation(entry.workspaceId(),
                    entry.conversationId(), new LinkedHashMap<>(), new LinkedHashMap<>()));
            conversation.chosen().put(entry.id(), matching);
            for (SecretRepository.Stored s : matching) {
                String value = value(entry, s);
                if (Secrets.copiedWhenBlankedOut(s.kind(), value)) {
                    conversation.copied().putIfAbsent(value, Secrets.replacement(s.kind()));
                }
            }
        }
        return conversations.values();
    }

    /** The text the finding stands for, or null when the chat no longer holds it there. */
    private static String value(PromptEntry entry, SecretRepository.Stored s) {
        String text = s.field().equals("prompt") ? entry.prompt() : entry.response();
        if (s.end() > text.length()) {
            return null;
        }
        String value = text.substring(s.start(), s.end());
        return Secrets.fingerprint(value).equals(s.fingerprint()) ? value : null;
    }

    /**
     * The name first, then the chats that only hold copies, then those the findings are in: until those are changed the
     * values can still be recognised, should sync read the conversation meanwhile.
     */
    private void blankOut(Conversation conversation, Count count) {
        List<SecretRepository.Turn> turns = conversation.conversationId() == null ? List.of() // and then has no name
                : repository.conversation(conversation.workspaceId(), conversation.conversationId(),
                        conversation.copied().keySet());
        turns.forEach(turn -> rename(turn, conversation.copied()));
        Set<Long> chats = new LinkedHashSet<>();
        turns.stream().filter(SecretRepository.Turn::holds).map(SecretRepository.Turn::id).forEach(chats::add);
        chats.removeAll(conversation.chosen().keySet());
        chats.addAll(conversation.chosen().keySet());
        for (long id : chats) {
            blankOut(id, conversation.chosen().getOrDefault(id, List.of()), conversation.copied(), count);
        }
    }

    private void rename(SecretRepository.Turn turn, Map<String, String> copied) {
        String name = turn.name();
        if (name == null || copied.isEmpty()) {
            return;
        }
        boolean cut = name.endsWith("…")
                || name.codePointCount(0, name.length()) >= PromptService.MAX_CONVERSATION_TITLE;
        String clean = Secrets.nameWithoutCopies(name, copied, cut);
        if (!clean.equals(name)) {
            repository.rename(turn.id(), PromptService.cutConversationTitle(clean));
        }
    }

    /** One chat: the chosen findings where they are, then every copy of the values to be copied. */
    private void blankOut(long id, List<SecretRepository.Stored> chosen, Map<String, String> copied, Count count) {
        PromptEntry entry;
        try {
            entry = prompts.get(id);
        } catch (NotFoundException e) {
            count.skipped += chosen.size();
            return;
        }
        StringBuilder prompt = new StringBuilder(entry.prompt());
        StringBuilder response = new StringBuilder(entry.response());
        Map<String, String> values = Secrets.longestFirst(); // what goes from the highlights of this chat
        values.putAll(copied);
        // checked again, as it was read again; from the end of each text, so the positions still to replace stay right
        List<SecretRepository.Stored> matching = chosen.stream().filter(s -> value(entry, s) != null)
                .sorted(Comparator.comparingInt(SecretRepository.Stored::start).reversed()).toList();
        count.skipped += chosen.size() - matching.size();
        for (SecretRepository.Stored s : matching) {
            (s.field().equals("prompt") ? prompt : response).replace(s.start(), s.end(), Secrets.replacement(s.kind()));
            values.put(value(entry, s), Secrets.replacement(s.kind()));
        }
        String cleanPrompt = Secrets.withoutCopies(prompt.toString(), copied);
        String cleanResponse = Secrets.withoutCopies(response.toString(), copied);
        boolean promptChanged = !cleanPrompt.equals(entry.prompt());
        boolean responseChanged = !cleanResponse.equals(entry.response());
        if (!promptChanged && !responseChanged) {
            return;
        }
        try {
            prompts.update(id, new PromptInput(null, null, promptChanged ? cleanPrompt : null,
                    responseChanged ? cleanResponse : null, null, null, null, null, null, null, null));
            highlights.blankOut(id, values);
            count.removed += matching.size();
            count.answers += matching.isEmpty() ? 0 : 1;
        } catch (ConflictException | NotFoundException e) {
            // the same chat, blanked out, is already saved in its workspace; or it was deleted
            count.skipped += chosen.isEmpty() ? 1 : matching.size();
        }
    }
}
