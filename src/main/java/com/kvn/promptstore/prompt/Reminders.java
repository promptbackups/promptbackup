package com.kvn.promptstore.prompt;

import java.time.LocalDate;
import java.util.List;

/**
 * The chats its user asked to come back to, the oldest day first: {@code total} of them (the list holds at most
 * {@value PromptService#REMINDERS_MOST}), {@code due} by {@code today}, the day they were counted for.
 */
public record Reminders(List<PromptSummary> items, long total, long due, LocalDate today) {

    /** How many chats have a reminder, and how many of them are due: what the sidebar shows. */
    public record Summary(long count, long due) {
    }
}
