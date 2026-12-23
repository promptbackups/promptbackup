package com.kvn.promptstore.template;

import java.text.Normalizer;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.ConflictException;
import com.kvn.promptstore.web.NotFoundException;

/**
 * Prompt templates: names are trimmed and at most 80 characters; the text is kept exactly as typed. Each template is a
 * slash command in AI tools connected over MCP, named after it ({@link #command}), so two templates can't share one.
 */
@Service
public class TemplateService {

    /** More than anyone scrolls through; keeps the sidebar list and the slash-command menu short. */
    public static final int MAX_TEMPLATES = 200;
    public static final int MAX_NAME = 80;
    public static final int MAX_BODY = 50_000;
    public static final int MAX_FIELDS = 20;
    static final int MAX_COMMAND = 64;

    private static final Pattern NOT_WORD = Pattern.compile("[^\\p{L}\\p{M}\\p{N}]+");

    private final TemplateRepository repository;
    private final ApplicationEventPublisher events;

    TemplateService(TemplateRepository repository, ApplicationEventPublisher events) {
        this.repository = repository;
        this.events = events;
    }

    public List<PromptTemplate> list() {
        return repository.findAll();
    }

    public PromptTemplate get(long id) {
        return repository.findById(id).orElseThrow(() -> notFound(id));
    }

    public Optional<PromptTemplate> findByCommand(String command) {
        return command == null ? Optional.empty() : repository.findByCommand(command);
    }

    @Transactional
    public PromptTemplate create(TemplateRequest request) {
        Checked t = check(request);
        if (repository.count() >= MAX_TEMPLATES) {
            throw new BadRequestException("Your prompt library already has " + MAX_TEMPLATES + " prompts, the most "
                    + "PromptBackup keeps. Delete one you no longer use, then save this one.");
        }
        long id = repository.insert(t.name, t.command, t.body, null, null).orElseThrow(() -> taken(t.command));
        events.publishEvent(new TemplatesChanged());
        return get(id);
    }

    @Transactional
    public PromptTemplate update(long id, TemplateRequest request) {
        get(id);
        Checked t = check(request);
        repository.findByCommand(t.command).filter(other -> other.id() != id).ifPresent(other -> {
            throw taken(t.command);
        });
        try {
            repository.update(id, t.name, t.command, t.body);
        } catch (DuplicateKeyException e) {
            throw taken(t.command);
        }
        events.publishEvent(new TemplatesChanged());
        return get(id);
    }

    @Transactional
    public void delete(long id) {
        if (repository.delete(id) == 0) {
            throw notFound(id);
        }
        events.publishEvent(new TemplatesChanged());
    }

    /**
     * Restoring a backup: adds the template unless one already has its command (or the list is full). Returns whether
     * it was added.
     */
    @Transactional
    public boolean restore(TemplateRequest request, Instant createdAt, Instant updatedAt) {
        Checked t = check(request);
        boolean added = repository.count() < MAX_TEMPLATES
                && repository.insert(t.name, t.command, t.body, createdAt, updatedAt).isPresent();
        if (added) {
            events.publishEvent(new TemplatesChanged());
        }
        return added;
    }

    /**
     * The slash-command name: lowercase words joined by hyphens ("Security review (strict)" -> security-review-strict).
     * Accents of Latin letters go so the command is easy to type (Résumé -> resume); other scripts stay as they are.
     */
    static String command(String name) {
        String decomposed = Normalizer.normalize(name, Normalizer.Form.NFKD);
        StringBuilder kept = new StringBuilder(decomposed.length());
        boolean latin = false;
        for (int i = 0; i < decomposed.length(); ) {
            int cp = decomposed.codePointAt(i);
            i += Character.charCount(cp);
            int type = Character.getType(cp);
            boolean mark = type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK
                    || type == Character.ENCLOSING_MARK;
            if (!mark) {
                latin = Character.UnicodeScript.of(cp) == Character.UnicodeScript.LATIN;
            } else if (latin) {
                continue;
            }
            kept.appendCodePoint(cp);
        }
        String words = NOT_WORD.matcher(Normalizer.normalize(kept, Normalizer.Form.NFC).toLowerCase(Locale.ROOT))
                .replaceAll("-");
        int start = 0;
        int end = words.length();
        while (start < end && words.charAt(start) == '-') {
            start++;
        }
        if (end - start > MAX_COMMAND) {
            end = start + MAX_COMMAND;
            if (Character.isHighSurrogate(words.charAt(end - 1))) {
                end--;
            }
        }
        while (end > start && words.charAt(end - 1) == '-') {
            end--;
        }
        return words.substring(start, end);
    }

    private record Checked(String name, String command, String body) {
    }

    private static Checked check(TemplateRequest r) {
        if (r == null || r.name() == null || r.name().isBlank()) {
            throw new BadRequestException("The prompt needs a name");
        }
        String name = r.name().strip();
        if (name.length() > MAX_NAME) {
            throw new BadRequestException("The name is too long: use at most " + MAX_NAME + " characters");
        }
        String command = command(name);
        if (command.isEmpty()) {
            throw new BadRequestException("The name needs at least one letter or digit: it becomes the prompt's "
                    + "slash command in your AI tools");
        }
        String body = r.body();
        if (body == null || body.isBlank()) {
            throw new BadRequestException("The prompt needs some text: the words you want to reuse");
        }
        if (body.length() > MAX_BODY) {
            throw new BadRequestException("The prompt is too long (" + body.length() + " characters): use at most "
                    + MAX_BODY);
        }
        int fields = Placeholders.fields(body).size();
        if (fields > MAX_FIELDS) {
            throw new BadRequestException("Use at most " + MAX_FIELDS + " different {{fields}}: this prompt has "
                    + fields);
        }
        return new Checked(name, command, body);
    }

    private ConflictException taken(String command) {
        String other = repository.findByCommand(command).map(PromptTemplate::name).orElse(command);
        return new ConflictException("A prompt named \"" + other + "\" already has the slash command " + command
                + ": choose another name");
    }

    private static NotFoundException notFound(long id) {
        return new NotFoundException("Prompt #" + id + " isn't in the prompt library; it may have been deleted");
    }
}
