package com.kvn.promptstore.prompt;

import java.time.LocalDate;
import java.util.List;

/**
 * Chats per day of one month, for the calendar in the filters. Days are local days, counted exactly like the From/To
 * date filter counts them, so a day's count is what picking that day shows. Days without chats are left out.
 *
 * @param month    {@code yyyy-MM}
 * @param total    chats in the month
 * @param previous the latest day with chats before this month, or null
 * @param next     the earliest day with chats after this month, or null
 */
public record PromptCalendar(String month, List<Day> days, long total, LocalDate previous, LocalDate next) {

    public record Day(LocalDate date, long count) {
    }
}
