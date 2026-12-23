package com.kvn.promptstore.template;

import java.text.Normalizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import com.kvn.promptstore.secret.SaveRules;
import com.kvn.promptstore.support.AdvisoryLocks;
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
 * Characters are counted as people count them: an emoji is one, though Java strings hold it as two units.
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
    /** A longer list of tags is refused before it is read: no one types that many, and reading it costs. */
    static final int MAX_TAG_ENTRIES = 100;
    /** Where the count of uses stops: far more than anyone uses a prompt, and never past what the column holds. */
    public static final int MAX_USES = 1_000_000_000;
    static final int MAX_COMMAND = 64;

    private static final Pattern NOT_WORD = Pattern.compile("[^\\p{L}\\p{M}\\p{N}]+");
    /** Any space, a no-break or ideographic one too, and line breaks. */
    private static final Pattern SPACES = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern LINE_BREAKS = Pattern.compile("\\R+");
    /** What a restore makes of times after it (or before 1970, which no prompt of the library can have). */
    private static final Instant EARLIEST = Instant.EPOCH;

    /** Held while prompts are added: those adding take their turn, so the library is counted right. */
    private static final String ADDING = "prompt-library";

    private final TemplateRepository repository;
    private final ApplicationEventPublisher events;
    private final SaveRules rules;
    private final AdvisoryLocks locks;

    TemplateService(TemplateRepository repository, ApplicationEventPublisher events, SaveRules rules,
            AdvisoryLocks locks) {
        this.repository = repository;
        this.events = events;
        this.rules = rules;
        this.locks = locks;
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
        locks.lock(ADDING);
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
     * command stays as it is. The count stops at {@link #MAX_USES}.
     */
    @Transactional
    public TemplateUses used(long id) {
        return repository.used(id, MAX_USES).orElseThrow(() -> notFound(id));
    }

    /** What a prompt file would add to the library; nothing is changed. */
    @Transactional(readOnly = true)
    TemplateImport previewImport(List<TemplateFiles.Row> prompts) {
        return plan(prompts, null);
    }

    /**
     * Adds the new prompts of a file, each one a slash command. One the library has already (the same text under its
     * name, or under that name numbered) is skipped; a name that is taken gets " (2)", " (3)" and so on; past
     * {@link #MAX_TEMPLATES} the rest are left out.
     */
    @Transactional
    TemplateImport importPrompts(List<TemplateFiles.Row> prompts) {
        locks.lock(ADDING); // before the library is read: another import's prompts count
        List<Checked> added = new ArrayList<>();
        TemplateImport done = plan(prompts, added);
        for (Checked t : added) {
            repository.insert(t.name, t.command, t.body, new TemplateRepository.Extras(
                            t.description == null ? "" : t.description, t.tags == null ? List.of() : t.tags, null,
                            null, null, 0, null))
                    .orElseThrow(() -> taken(t.command)); // saved meanwhile: nothing is imported, try again
        }
        if (!added.isEmpty()) {
            events.publishEvent(new TemplatesChanged());
        }
        return done;
    }

    /** What becomes of each prompt of a file; those to add go to {@code add} when it is given. */
    private TemplateImport plan(List<TemplateFiles.Row> prompts, List<Checked> add) {
        Map<String, String> bodies = new HashMap<>(); // by command: the library's, and what the file adds
        repository.findAll().forEach(t -> bodies.put(t.command(), t.body()));
        int room = Math.max(0, MAX_TEMPLATES - bodies.size());
        List<TemplateImport.Item> items = new ArrayList<>();
        int added = 0;
        int there = 0;
        int refused = 0;
        int overLimit = 0;
        for (TemplateFiles.Row row : prompts) {
            TemplateRequest request = cleaned(row.request());
            Checked t;
            try {
                if (row.problem() != null) {
                    throw new BadRequestException(row.problem());
                }
                t = check(request);
            } catch (BadRequestException e) {
                items.add(new TemplateImport.Item(request.name() == null ? "" : Text.truncate(request.name().strip(),
                        MAX_NAME), TemplateImport.Status.NOT_IMPORTABLE, e.getMessage(), request.body()));
                refused++;
                continue;
            }
            Checked free = t;
            boolean same = false;
            for (int n = 2; bodies.containsKey(free.command); n++) {
                if (bodies.get(free.command).equals(t.body)) {
                    same = true;
                    break;
                }
                free = numbered(t, n);
            }
            if (same) {
                items.add(new TemplateImport.Item(free.name, TemplateImport.Status.ALREADY_THERE,
                        "Already in your library", free.body));
                there++;
            } else if (added >= room) {
                items.add(new TemplateImport.Item(free.name, TemplateImport.Status.NOT_IMPORTABLE,
                        "The library keeps at most " + MAX_TEMPLATES + " prompts, and it is full", free.body));
                refused++;
                overLimit++;
            } else {
                bodies.put(free.command, free.body);
                items.add(new TemplateImport.Item(free.name, TemplateImport.Status.NEW, free == t ? null
                        : "The name \"" + t.name + "\" is taken", free.body));
                added++;
                if (add != null) {
                    add.add(free);
                }
            }
        }
        return new TemplateImport(items, added, there, refused, overLimit, MAX_TEMPLATES);
    }

    /**
     * A file isn't a JSON request body, so the cloud's check of those never reads it: keys and passwords are taken out
     * of its prompts here (the desktop keeps them word for word).
     */
    private TemplateRequest cleaned(TemplateRequest r) {
        return new TemplateRequest(rules.clean(r.name()), rules.clean(r.body()), rules.clean(r.description()),
                r.tags() == null ? null : r.tags().stream().map(rules::clean).toList());
    }

    /** The prompt named "name (n)", the name cut short where needed so the number stays in name and command. */
    private static Checked numbered(Checked t, int n) {
        String suffix = " (" + n + ")";
        String base = t.name;
        while (true) {
            if (command(base).isEmpty()) {
                base = t.command; // the cut took every letter: a name of mostly signs
            }
            if (base.length() + suffix.length() <= MAX_NAME && command(base + suffix).endsWith("-" + n)) {
                break;
            }
            base = base.substring(0, base.offsetByCodePoints(base.length(), -1)).strip();
        }
        String name = base + suffix;
        return new Checked(name, command(name), t.body, t.description, t.tags);
    }

    /** What became of a prompt of a backup that was restored. */
    public enum Restored {
        ADDED,
        /** One with its slash command is in the library already. */
        ALREADY_THERE,
        /** The library has {@link #MAX_TEMPLATES} prompts. */
        LIBRARY_FULL,
        /** It has no name or no text, or they are beyond what a prompt can be. */
        INVALID
    }

    /**
     * Restoring a backup: adds the template, with its description, tags, star and uses, unless one already has its
     * command or the library is full. Null values (a backup from before the library) mean none: no description, no
     * tags, no star, no uses. A file edited by hand, or from a version with other limits, never fails the restore:
     * the tags are tidied and the first 10 that can be tags kept, the description is cut to 500 characters, the uses
     * kept between 0 and {@link #MAX_USES}, and a time after now (or before 1970) becomes now. A template that is
     * still not one (no name or text, a NUL character, or too long) is left out: {@link Restored#INVALID}, whether or
     * not the library is full. Run in a savepoint, so that one the database refuses all the same throws without
     * spoiling the rest of the restore, which goes on.
     */
    @Transactional(propagation = Propagation.NESTED)
    public Restored restore(TemplateRequest request, Instant createdAt, Instant updatedAt, Instant starredAt,
            Long useCount, Instant lastUsedAt) {
        Checked t;
        try {
            String name = request.name() == null ? null : LINE_BREAKS.matcher(request.name()).replaceAll(" ");
            t = check(new TemplateRequest(name, request.body(), restoredDescription(request.description()),
                    restoredTags(request.tags())));
        } catch (BadRequestException e) {
            return Restored.INVALID;
        }
        if (repository.findByCommand(t.command).isPresent()) {
            return Restored.ALREADY_THERE;
        }
        if (repository.count() >= MAX_TEMPLATES) {
            return Restored.LIBRARY_FULL;
        }
        Instant now = Instant.now();
        boolean added = repository.insert(t.name, t.command, t.body, new TemplateRepository.Extras(
                t.description == null ? "" : t.description, t.tags == null ? List.of() : t.tags,
                restoredTime(createdAt, now), restoredTime(updatedAt, now), restoredTime(starredAt, now),
                useCount == null ? 0 : Math.clamp(useCount, 0, MAX_USES), restoredTime(lastUsedAt, now)))
                .isPresent();
        if (!added) {
            return Restored.ALREADY_THERE; // another one took the command meanwhile
        }
        events.publishEvent(new TemplatesChanged());
        return Restored.ADDED;
    }

    /** A restored description: without NUL characters, which can't be stored, and at most 500 characters. */
    private static String restoredDescription(String given) {
        if (given == null) {
            return null;
        }
        String description = given.replace("\u0000", "").strip();
        return description.codePointCount(0, description.length()) <= MAX_DESCRIPTION ? description
                : description.substring(0, description.offsetByCodePoints(0, MAX_DESCRIPTION)).strip();
    }

    /**
     * A restored prompt's tags: the first 10 that are tags today, tidied as {@link #tags} does; one alike but for case,
     * too long, or with a comma or a NUL character in it is left out. Reads no further than it needs.
     */
    private static List<String> restoredTags(List<String> given) {
        if (given == null) {
            return null;
        }
        Map<String, String> kept = new LinkedHashMap<>();
        for (int i = 0; i < given.size() && kept.size() < MAX_TAGS; i++) {
            String clean = cleanTag(given.get(i));
            if (clean != null && clean.indexOf(',') < 0 && clean.indexOf('\u0000') < 0 && length(clean) <= MAX_TAG) {
                kept.putIfAbsent(clean.toLowerCase(Locale.ROOT), clean);
            }
        }
        return List.copyOf(kept.values());
    }

    /** A restored time: after {@code now}, or before 1970, it is {@code now} (a star stays a star). */
    private static Instant restoredTime(Instant given, Instant now) {
        return given == null ? null : given.isAfter(now) || given.isBefore(EARLIEST) ? now : given;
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
        Text.requireNoNul(r.name(), "The name"); // here, so a restore counts it invalid before the library is full
        Text.requireNoNul(r.body(), "The prompt");
        String name = r.name().strip();
        if (LINE_BREAKS.matcher(name).find()) {
            throw new BadRequestException("The name must be on one line");
        }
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
        int length = length(description);
        if (length > MAX_DESCRIPTION) {
            throw new BadRequestException("The description is too long (" + length + " characters): use at most "
                    + MAX_DESCRIPTION);
        }
        return description;
    }

    /** Characters as people count them: an emoji is one. */
    private static int length(String text) {
        return text.codePointCount(0, text.length());
    }

    /** A tag trimmed, its spaces (of any kind, line breaks too) made single; null when nothing is left. */
    private static String cleanTag(String tag) {
        if (tag == null) {
            return null;
        }
        String clean = SPACES.matcher(tag).replaceAll(" ").strip();
        return clean.isEmpty() ? null : clean;
    }

    /**
     * Each tag trimmed with its spaces made single, blanks left out, and one of each whatever its case (the first
     * spelling stays); null when not given. A list of more than 100 is refused before it is read.
     */
    static List<String> tags(List<String> given) {
        if (given == null) {
            return null;
        }
        if (given.size() > MAX_TAG_ENTRIES) {
            throw new BadRequestException("Use at most " + MAX_TAGS + " tags: this list has " + given.size());
        }
        Map<String, String> kept = new LinkedHashMap<>();
        for (String tag : given) {
            String clean = cleanTag(tag);
            if (clean == null) {
                continue;
            }
            Text.requireNoNul(clean, "A tag");
            if (clean.indexOf(',') >= 0) {
                throw new BadRequestException("A tag can't have a comma in it: commas separate tags (\"" + clean
                        + "\")");
            }
            if (length(clean) > MAX_TAG) {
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
