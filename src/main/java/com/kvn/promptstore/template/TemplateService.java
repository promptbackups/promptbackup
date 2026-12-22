package com.kvn.promptstore.template;

import java.text.Normalizer;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.kvn.promptstore.support.Text;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.ConflictException;
import com.kvn.promptstore.web.NotFoundException;

/**
 * Prompt templates, the prompts of the prompt library: names are trimmed and at most 80 characters; the text is kept
 * exactly as typed. Each template is a slash command in AI tools connected over MCP, named after it ({@link #command}),
 * so two templates can't share one. In the library each one also has a description (trimmed, at most 500 characters),
 * up to 10 tags (each trimmed, its spaces made single, at most 40 characters, none alike but for case: the first
 * spelling stays), a star, and how often it was used on this PC: copied in the app or run as a slash command.
 */
@Service
public class TemplateService {

    /** More than anyone scrolls through; keeps the sidebar list and the slash-command menu short. */
    public static final int MAX_TEMPLATES = 200;
    public static final int MAX_NAME = 80;
    public static final int MAX_BODY = 50_000;
    public static final int MAX_FIELDS = 20;
    public static final int MAX_DESCRIPTION = 500;
    public static final int MAX_TAGS = 10;
    public static final int MAX_TAG = 40;
    static final int MAX_COMMAND = 64;

    private static final Pattern NOT_WORD = Pattern.compile("[^\\p{L}\\p{M}\\p{N}]+");
    private static final Pattern SPACES = Pattern.compile("\\s+");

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
        long id = repository.insert(t.name, t.command, t.body, new TemplateRepository.Extras(
                        t.description == null ? "" : t.description, t.tags == null ? List.of() : t.tags, null, null,
                        null, 0, null))
                .orElseThrow(() -> taken(t.command));
        events.publishEvent(new TemplatesChanged());
        return get(id);
    }

    /** Edits it; a description or tags left out stay as they are. */
    @Transactional
    public PromptTemplate update(long id, TemplateRequest request) {
        PromptTemplate current = get(id);
        Checked t = check(request);
        repository.findByCommand(t.command).filter(other -> other.id() != id).ifPresent(other -> {
            throw taken(t.command);
        });
        try {
            repository.update(id, t.name, t.command, t.body, t.description == null ? current.description()
                    : t.description, t.tags == null ? current.tags() : t.tags);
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

    /** Stars it in the library (starring again keeps the first time). The slash command stays as it is. */
    @Transactional
    public PromptTemplate star(long id) {
        if (repository.star(id) == 0) {
            throw notFound(id);
        }
        return get(id);
    }

    @Transactional
    public void unstar(long id) {
        if (repository.unstar(id) == 0) {
            throw notFound(id);
        }
    }

    /**
     * Counts a use on this PC: copied in the app or run as a slash command. Only the count and when changes; the slash
     * command stays as it is.
     */
    @Transactional
    public PromptTemplate used(long id) {
        if (repository.used(id) == 0) {
            throw notFound(id);
        }
        return get(id);
    }

    /**
     * Restoring a backup: adds the template, with its description, tags, star and uses, unless one already has its
     * command (or the library is full). Returns whether it was added. Null values (a backup from before the library)
     * mean none: no description, no tags, no star, no uses.
     */
    @Transactional
    public boolean restore(TemplateRequest request, Instant createdAt, Instant updatedAt, Instant starredAt,
            Integer useCount, Instant lastUsedAt) {
        Checked t = check(request);
        boolean added = repository.count() < MAX_TEMPLATES
                && repository.insert(t.name, t.command, t.body, new TemplateRepository.Extras(
                        t.description == null ? "" : t.description, t.tags == null ? List.of() : t.tags, createdAt,
                        updatedAt, starredAt, useCount == null ? 0 : Math.max(0, useCount), lastUsedAt)).isPresent();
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

    /** What a request says, checked; a null description or tags: not given. */
    private record Checked(String name, String command, String body, String description, List<String> tags) {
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
        return new Checked(name, command, body, description(r.description()), tags(r.tags()));
    }

    /** Trimmed; null when not given. */
    private static String description(String given) {
        if (given == null) {
            return null;
        }
        Text.requireNoNul(given, "The description");
        String description = given.strip();
        if (description.length() > MAX_DESCRIPTION) {
            throw new BadRequestException("The description is too long (" + description.length()
                    + " characters): use at most " + MAX_DESCRIPTION);
        }
        return description;
    }

    /**
     * Each tag trimmed with its spaces made single, blanks left out, and one of each whatever its case (the first
     * spelling stays); null when not given.
     */
    static List<String> tags(List<String> given) {
        if (given == null) {
            return null;
        }
        Map<String, String> kept = new LinkedHashMap<>();
        for (String tag : given) {
            if (tag == null || tag.isBlank()) {
                continue;
            }
            Text.requireNoNul(tag, "A tag");
            String clean = SPACES.matcher(tag.strip()).replaceAll(" ");
            if (clean.indexOf(',') >= 0) {
                throw new BadRequestException("A tag can't have a comma in it: commas separate tags (\"" + clean
                        + "\")");
            }
            if (clean.length() > MAX_TAG) {
                throw new BadRequestException("The tag \"" + clean + "\" is too long: use at most " + MAX_TAG
                        + " characters");
            }
            kept.putIfAbsent(clean.toLowerCase(Locale.ROOT), clean);
        }
        if (kept.size() > MAX_TAGS) {
            throw new BadRequestException("Use at most " + MAX_TAGS + " tags: this prompt has " + kept.size());
        }
        return List.copyOf(kept.values());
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
