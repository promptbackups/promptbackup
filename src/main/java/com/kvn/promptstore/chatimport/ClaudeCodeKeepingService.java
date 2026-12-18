package com.kvn.promptstore.chatimport;

import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.ConflictException;
import java.io.InputStream;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Keeps Claude Code sessions automatically: Claude Code's SessionEnd hook (installer/scripts/keep-claude-code-sessions.ps1,
 * running as the person, since this service can't read their profile) hands each session over, and it is imported like
 * Backup & restore's import, so only what is new is added. Keeping can be turned off; the hook then takes itself out of
 * Claude Code's settings and says so, and Connect AI tools turns it on again.
 */
@Service
public class ClaudeCodeKeepingService {

    /** A run of the hook names itself (a GUID): longer names are refused. */
    static final int MAX_ROUND = 64;

    private final JdbcClient jdbc;
    private final ChatImportService imports;

    ClaudeCodeKeepingService(JdbcClient jdbc, ChatImportService imports) {
        this.jdbc = jdbc;
        this.imports = imports;
    }

    public ClaudeCodeKeeping status() {
        return jdbc.sql("""
                select turned_off, turned_off_at, hook_added_at, hook_removed_at, last_kept_at, last_added, sessions_kept
                from claude_code_keeping where id = 1""").query(ClaudeCodeKeepingService::row).optional()
                .orElse(ClaudeCodeKeeping.NOTHING_YET);
    }

    /**
     * One session handed over by the hook's run {@code round}: imported (only a Claude Code session is taken), and
     * counted for the line in Backup & restore. Refused while keeping is turned off.
     */
    public ChatImportResult keep(InputStream session, String round) {
        String run = round == null || round.isBlank() ? null : round.strip();
        if (run != null && run.length() > MAX_ROUND) {
            throw new BadRequestException("The round name is too long: use at most " + MAX_ROUND + " characters");
        }
        if (status().turnedOff()) {
            throw new ConflictException("Keeping Claude Code sessions is turned off in PromptBackup");
        }
        ChatImportResult result = imports.importClaudeCodeSession(session);
        jdbc.sql("""
                insert into claude_code_keeping (id, last_kept_at, last_round, last_added, sessions_kept)
                values (1, now(), cast(:round as text), :added, 1)
                on conflict (id) do update set last_kept_at = now(), hook_removed_at = null,
                    sessions_kept = claude_code_keeping.sessions_kept + 1,
                    last_added = case when cast(:round as text) is not null
                            and claude_code_keeping.last_round = cast(:round as text)
                        then claude_code_keeping.last_added + :added else :added end,
                    last_round = cast(:round as text)""").param("round", run).param("added", result.added()).update();
        return result;
    }

    /** Turned off or on again in Backup & restore; turning on while the hook is still in Claude Code keeps it there. */
    public ClaudeCodeKeeping turn(boolean off) {
        jdbc.sql("""
                insert into claude_code_keeping (id, turned_off, turned_off_at)
                values (1, :off, case when :off then now() end)
                on conflict (id) do update set turned_off = :off,
                    turned_off_at = case when :off then coalesce(claude_code_keeping.turned_off_at, now()) end""")
                .param("off", off).update();
        return status();
    }

    /** Connect AI tools put the hook into Claude Code: keeping is on. */
    public ClaudeCodeKeeping connected() {
        jdbc.sql("""
                insert into claude_code_keeping (id, hook_added_at) values (1, now())
                on conflict (id) do update set turned_off = false, turned_off_at = null, hook_removed_at = null,
                    hook_added_at = now()""").update();
        return status();
    }

    /** The hook took itself out of Claude Code's settings, since keeping was turned off. */
    public ClaudeCodeKeeping hookRemoved() {
        jdbc.sql("""
                insert into claude_code_keeping (id, hook_removed_at) values (1, now())
                on conflict (id) do update set hook_removed_at = now()""").update();
        return status();
    }

    private static ClaudeCodeKeeping row(ResultSet rs, int n) throws SQLException {
        return new ClaudeCodeKeeping(rs.getBoolean(1), instant(rs.getTimestamp(2)), instant(rs.getTimestamp(3)),
                instant(rs.getTimestamp(4)), instant(rs.getTimestamp(5)), rs.getInt(6), rs.getLong(7));
    }

    private static Instant instant(Timestamp at) {
        return at == null ? null : at.toInstant();
    }
}
