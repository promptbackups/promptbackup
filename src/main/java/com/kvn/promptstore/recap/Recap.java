package com.kvn.promptstore.recap;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * "Your 2026 in AI chats": one year of chats from every AI tool, counted on this PC (nothing is sent anywhere). Every
 * number is about the chats created in {@code year}, in local time as the date filter and the calendar count days, and
 * of one workspace when {@code workspaceId} is set.
 *
 * @param total             chats created in the year
 * @param previousYearTotal chats created in the year before (0 when it had none)
 * @param previousYear      the latest earlier year with chats, or null
 * @param nextYear          the earliest later year with chats, or null
 * @param activeDays        days with at least one chat
 * @param longestStreak     the longest run of days in a row with chats (the first of equal runs), or null
 * @param busiestDay        the day with the most chats (the first of equal days), or null
 * @param months            chats per month, January first (12)
 * @param weekdays          chats per day of the week, Monday first (7)
 * @param hours             chats per hour of the day, 0:00 first (24)
 * @param days              chats per day of the year, 1 January first (365, or 366 in a leap year)
 * @param tools             chats per source (the AI tool or app that saved them), most first, at most 10
 * @param models            chats per model, most first, the top 5 ({@code modelCount}: how many models in all)
 * @param workspaces        chats per workspace, most first, the top 5 ({@code workspaceCount}: how many in all)
 * @param topics            chats per tag, most first, the top 10
 * @param code              the code blocks of the year's answers
 * @param starred           the year's chats that are starred
 * @param highlights        highlights in the year's chats
 * @param first             the first chat of the year, or null
 * @param mostAsked         the question asked most often (at least twice), or null
 */
public record Recap(int year, Long workspaceId, long total, long previousYearTotal, Integer previousYear,
        Integer nextYear, int activeDays, Streak longestStreak, Day busiestDay, List<Long> months, List<Long> weekdays,
        List<Long> hours, List<Long> days, List<Count> tools, List<Count> models, int modelCount,
        List<WorkspaceCount> workspaces, int workspaceCount, List<Count> topics, Code code, long starred,
        long highlights, Chat first, Asked mostAsked) {

    /** Days in a row with chats, from and to included. */
    public record Streak(int days, LocalDate from, LocalDate to) {
    }

    public record Day(LocalDate date, long count) {
    }

    public record Count(String name, long count) {
    }

    public record WorkspaceCount(long id, String name, long count) {
    }

    /**
     * @param blocks        every code block, plain text included
     * @param languages     blocks per language, most first, the top 5, without plain text
     * @param languageCount how many languages in all, without plain text
     */
    public record Code(long blocks, List<Count> languages, int languageCount) {
    }

    /** A chat, with the start of its question as the list shows it. */
    public record Chat(long id, String prompt, Instant createdAt) {
    }

    /**
     * The same question asked several times (the same characters besides white space, whatever the case, as "Compare
     * answers" finds them): the last time it was asked, and how many times.
     */
    public record Asked(long id, String prompt, long times) {
    }
}
