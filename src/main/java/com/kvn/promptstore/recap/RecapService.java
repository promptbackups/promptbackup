package com.kvn.promptstore.recap;

import java.time.Instant;
import java.time.LocalDate;
import java.time.Year;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Works out a year's recap from the chats on this PC. Days, weekdays and hours are local, like the date filter's: the
 * year's chat times are read once and counted here, in the zone of this PC (also across daylight saving changes).
 */
@Service
public class RecapService {

    static final int TOOLS = 10;
    static final int TOP = 5;
    static final int TOPICS = 10;

    private final RecapRepository repository;

    RecapService(RecapRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public Recap recap(int year, Long workspaceId) {
        ZoneId zone = ZoneId.systemDefault();
        Instant from = startOf(year, zone);
        Instant to = startOf(year + 1, zone);
        RecapRepository.Span span = new RecapRepository.Span(from, to, workspaceId);

        long[] months = new long[12];
        long[] weekdays = new long[7];
        long[] hours = new long[24];
        long[] perDay = new long[Year.of(year).length()];
        Map<LocalDate, Long> days = new TreeMap<>();
        List<Instant> times = repository.times(span);
        for (Instant time : times) {
            ZonedDateTime local = time.atZone(zone);
            months[local.getMonthValue() - 1]++;
            weekdays[local.getDayOfWeek().getValue() - 1]++;
            hours[local.getHour()]++;
            perDay[local.getDayOfYear() - 1]++;
            days.merge(local.toLocalDate(), 1L, Long::sum);
        }

        List<Recap.Count> models = repository.countsBy(span, "p.model", null);
        List<Recap.WorkspaceCount> workspaces = repository.workspaces(span);
        List<Recap.Count> languages = repository.languages(span);
        Recap.Code code = new Recap.Code(repository.codeBlocks(span), top(languages, TOP), languages.size());

        return new Recap(year, workspaceId, times.size(),
                repository.count(new RecapRepository.Span(startOf(year - 1, zone), from, workspaceId)),
                repository.latestBefore(from, workspaceId).map(at -> at.atZone(zone).getYear()).orElse(null),
                repository.earliestFrom(to, workspaceId).map(at -> at.atZone(zone).getYear()).orElse(null),
                days.size(), longestStreak(days), busiestDay(days), list(months), list(weekdays), list(hours),
                list(perDay), repository.countsBy(span, "p.source", TOOLS), top(models, TOP), models.size(),
                top(workspaces, TOP), workspaces.size(), repository.topics(span, TOPICS), code,
                repository.starred(span), repository.highlights(span), repository.first(span).orElse(null),
                repository.mostAsked(span).orElse(null));
    }

    private static Instant startOf(int year, ZoneId zone) {
        return LocalDate.of(year, 1, 1).atStartOfDay(zone).toInstant();
    }

    /** The longest run of days in a row; of equal runs, the first. {@code days} in date order. */
    static Recap.Streak longestStreak(Map<LocalDate, Long> days) {
        Recap.Streak best = null;
        LocalDate start = null;
        LocalDate previous = null;
        for (LocalDate day : days.keySet()) {
            if (previous == null || !day.equals(previous.plusDays(1))) {
                start = day;
            }
            int length = (int) (day.toEpochDay() - start.toEpochDay()) + 1;
            if (best == null || length > best.days()) {
                best = new Recap.Streak(length, start, day);
            }
            previous = day;
        }
        return best;
    }

    /** The day with the most chats; of equal days, the first. {@code days} in date order. */
    static Recap.Day busiestDay(Map<LocalDate, Long> days) {
        Recap.Day best = null;
        for (Map.Entry<LocalDate, Long> day : days.entrySet()) {
            if (best == null || day.getValue() > best.count()) {
                best = new Recap.Day(day.getKey(), day.getValue());
            }
        }
        return best;
    }

    private static List<Long> list(long[] counts) {
        return Arrays.stream(counts).boxed().toList();
    }

    private static <T> List<T> top(List<T> items, int n) {
        return items.size() <= n ? items : List.copyOf(items.subList(0, n));
    }
}
