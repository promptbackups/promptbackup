package com.kvn.promptstore.support;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Breaks a restart loop. An installed PromptBackup ends when it runs out of memory (-XX:+ExitOnOutOfMemoryError), and
 * Windows starts it again (installer/scripts/setup-services.ps1): if something it does soon after every start runs it
 * out of memory, it would end and start for ever. So each start is written down ({@value #FILE} in the backups folder:
 * when, which process, whether it stopped normally), and when each of the last {@value #STARTS} starts ended without
 * stopping normally, each within {@link #WITHIN} of the next, this start leaves the background jobs that read every
 * chat paused (the code library, the keys and passwords check, checklists, automatic tags, sync to cloud on its clock),
 * and the page and the log say so. The next start after a normal stop (a restart of the computer, an update) runs them
 * again.
 */
@Component
public class RestartLoop {

    private static final Logger log = LoggerFactory.getLogger(RestartLoop.class);

    public static final String FILE = "promptbackup-starts.txt";

    /** How many unexpected ends in a row pause the background jobs. */
    static final int STARTS = 3;

    /** How soon after a start an unexpected end counts. */
    static final Duration WITHIN = Duration.ofMinutes(10);

    /** How many starts the record keeps. */
    private static final int KEEP = 6;

    static final String PAUSED = "PromptBackup stopped unexpectedly " + STARTS + " times in a row soon after starting,"
            + " so its background work is paused: filling the code library, checking chats for keys and passwords,"
            + " counting checklists, adding automatic tags and, if it is on, Sync to cloud. Everything else works as"
            + " usual. The work starts again the next time PromptBackup starts after a normal stop, such as a restart"
            + " of the computer. If this keeps happening, the app's log has the details.";

    /** One start: when, the process, and whether it stopped normally. */
    record Start(Instant at, long pid, boolean stopped) {

        String line() {
            return at + " " + pid + " " + (stopped ? "stopped" : "started");
        }

        static Optional<Start> of(String line) {
            String[] part = line.strip().split(" ");
            if (part.length != 3 || !(part[2].equals("started") || part[2].equals("stopped"))) {
                return Optional.empty();
            }
            try {
                return Optional.of(new Start(Instant.parse(part[0]), Long.parseLong(part[1]), part[2].equals("stopped")));
            } catch (DateTimeParseException | NumberFormatException e) {
                return Optional.empty();
            }
        }

        /** Its process still runs (another copy of the app on the same folder, such as the tests' Spring contexts). */
        boolean running() {
            Optional<ProcessHandle> process = ProcessHandle.of(pid).filter(ProcessHandle::isAlive);
            if (process.isEmpty()) {
                return false;
            }
            Optional<Instant> began = process.get().info().startInstant();
            return began.isEmpty() || !began.get().isAfter(at); // a newer process with the same number is another one
        }

        boolean endedUnexpectedly() {
            return !stopped && !running();
        }
    }

    private final Path file;
    private final Start start;
    private final String paused;

    @Autowired
    RestartLoop(@Value("${promptstore.backup.dir:backups}") String dir) {
        this(Path.of(dir).toAbsolutePath().normalize(), Instant.now(), ProcessHandle.current().pid());
    }

    RestartLoop(Path dir, Instant now, long pid) {
        this.file = dir.resolve(FILE);
        this.start = new Start(now, pid, false);
        List<Start> before = read();
        this.paused = loop(before, now) ? PAUSED : null;
        if (paused != null) {
            log.warn("{} The last starts: {}", PAUSED, before.stream().map(Start::line).toList());
        }
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            log.warn("{} can't be made, so a restart loop can't be noticed: {}", dir, e.toString());
        }
        before.add(start);
        write(before);
    }

    /** Whether the background jobs that read every chat are paused for this run. */
    public boolean paused() {
        return paused != null;
    }

    /** Why they are paused, in plain words; null while they run. */
    public String message() {
        return paused;
    }

    /** Each of the last {@link #STARTS} starts ended unexpectedly within {@link #WITHIN} of the next one (or now). */
    static boolean loop(List<Start> before, Instant now) {
        if (before.size() < STARTS) {
            return false;
        }
        Instant next = now;
        for (Start s : before.subList(before.size() - STARTS, before.size()).reversed()) {
            if (!s.endedUnexpectedly() || s.at().isAfter(next) || Duration.between(s.at(), next).compareTo(WITHIN) > 0) {
                return false;
            }
            next = s.at();
        }
        return true;
    }

    /** A normal stop (Ctrl+C from the service, a shutdown): this start doesn't count towards a loop. */
    @EventListener(ContextClosedEvent.class)
    void stopped() {
        List<Start> starts = read();
        starts.removeIf(start::equals);
        starts.add(new Start(start.at(), start.pid(), true));
        write(starts);
    }

    private List<Start> read() {
        List<Start> starts = new ArrayList<>();
        try {
            SmallFiles.read(file).ifPresent(text -> text.lines().map(Start::of).flatMap(Optional::stream)
                    .forEach(starts::add));
        } catch (IOException e) {
            log.warn("The record of PromptBackup's starts can't be read, so it starts afresh: {}", e.getMessage());
        }
        return starts;
    }

    private void write(List<Start> starts) {
        StringBuilder text = new StringBuilder();
        for (Start s : starts.subList(Math.max(0, starts.size() - KEEP), starts.size())) {
            text.append(s.line()).append('\n');
        }
        try {
            SmallFiles.write(file, text.toString());
        } catch (IOException e) {
            log.warn("{} can't be written, so a restart loop can't be noticed: {}", file, e.toString());
        }
    }
}
