package com.kvn.promptstore.chatimport;

import java.time.Instant;

/**
 * Claude Code sessions kept automatically, for the line in Backup & restore: whether keeping is turned off (and since
 * when), when Connect AI tools put the session hook into Claude Code and when the hook took itself out, when a session
 * was last handed over, how many chats the hook's last run added, and how many sessions were handed over in all.
 */
public record ClaudeCodeKeeping(boolean turnedOff, Instant turnedOffAt, Instant hookAddedAt, Instant hookRemovedAt,
        Instant lastKeptAt, int lastAdded, long sessionsKept) {

    static final ClaudeCodeKeeping NOTHING_YET = new ClaudeCodeKeeping(false, null, null, null, null, 0, 0);
}
