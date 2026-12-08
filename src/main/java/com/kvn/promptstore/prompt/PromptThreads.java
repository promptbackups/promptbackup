package com.kvn.promptstore.prompt;

import java.util.List;
import org.springframework.stereotype.Component;

/**
 * The chats of a conversation, for the rest of the app: the exchanges of a chat's conversation (or session) without
 * the rest of what {@link PromptService} does, so a part that {@link PromptService} itself uses can ask too.
 */
@Component
public class PromptThreads {

    private final PromptRepository repository;

    PromptThreads(PromptRepository repository) {
        this.repository = repository;
    }

    /**
     * The ids of every exchange of this one's conversation (or session), oldest first, however long; only its own when
     * it has neither; none when it doesn't exist.
     */
    public List<Long> ids(long promptId) {
        return repository.threadIds(promptId);
    }
}
