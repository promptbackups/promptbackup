package com.kvn.promptstore.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * The calendar in the filters: chats per day of one month, for the search and filters on screen but not the dates
 * (picking a day sets those). Days are local days, exactly as the From/To date filter counts them.
 */
class CalendarApiTest extends ApiTestSupport {

    private long add(String ws, String prompt, String response, String model, List<String> tags, LocalDateTime at) {
        var body = new HashMap<String, Object>(Map.of("workspace", ws, "prompt", prompt, "response", response, "tags", tags));
        if (model != null) {
            body.put("model", model);
        }
        long id = readLong(postJson("/api/prompts", body), "$.id");
        jdbc.sql("update prompt_entry set created_at = ? where id = ?")
                .params(at.atZone(ZoneId.systemDefault()).toOffsetDateTime(), id).update();
        return id;
    }

    private long add(String prompt, LocalDateTime at) {
        return add("alpha", prompt, "An answer.", null, List.of(), at);
    }

    private static LocalDateTime at(String date, String time) {
        return LocalDate.parse(date).atTime(LocalTime.parse(time));
    }

    private MvcTestResult calendar(String... params) {
        var request = mvc.get().uri("/api/prompts/calendar");
        for (int i = 0; i < params.length; i += 2) {
            request = request.param(params[i], params[i + 1]);
        }
        return request.exchange();
    }

    private MvcTestResult ok(String... params) {
        var result = calendar(params);
        assertThat(result).hasStatusOk();
        return result;
    }

    private static Map<String, Long> days(MvcTestResult result) {
        Map<String, Long> days = new java.util.LinkedHashMap<>();
        List<String> dates = list(result, "$.days[*].date");
        List<Number> counts = list(result, "$.days[*].count");
        for (int i = 0; i < dates.size(); i++) {
            days.put(dates.get(i), counts.get(i).longValue());
        }
        return days;
    }

    @Test
    void countsChatsPerLocalDayWithTheEdgesOfTheMonth() {
        add("last second of October", at("2026-10-31", "23:59:59"));
        add("first second of November", at("2026-11-01", "00:00:00"));
        add("morning", at("2026-11-03", "08:00"));
        add("evening", at("2026-11-03", "21:30"));
        add("midday", at("2026-11-14", "12:00"));
        add("last second of November", at("2026-11-30", "23:59:59"));
        add("first second of December", at("2026-12-01", "00:00:00"));

        var result = ok("month", "2026-11");

        assertThat(read(result, "$.month").toString()).isEqualTo("2026-11");
        assertThat(days(result)).containsExactly(Map.entry("2026-11-01", 1L), Map.entry("2026-11-03", 2L),
                Map.entry("2026-11-14", 1L), Map.entry("2026-11-30", 1L));
        assertThat(readLong(result, "$.total")).isEqualTo(5);
        assertThat(read(result, "$.previous").toString()).isEqualTo("2026-10-31");
        assertThat(read(result, "$.next").toString()).isEqualTo("2026-12-01");
    }

    @Test
    void eachDayCountsWhatTheDateFilterShowsForThatDay() {
        add("early", at("2026-11-02", "00:00:00"));
        add("late", at("2026-11-02", "23:59:59"));
        add("next day", at("2026-11-03", "00:00:00"));
        add("kafka retry", at("2026-11-20", "10:00"));

        Map<String, Long> days = days(ok("month", "2026-11"));

        assertThat(days).hasSize(3);
        days.forEach((day, count) -> {
            var search = mvc.get().uri("/api/prompts/search").param("from", day).param("to", day).exchange();
            assertThat(readLong(search, "$.total")).as(day).isEqualTo(count);
        });
    }

    @Test
    void followsTheSearchAndTheFiltersButNotTheDates() {
        add("alpha", "kafka consumer lag", "Check the offsets.", "gpt-5.1", List.of("kafka"), at("2026-11-05", "10:00"));
        add("alpha", "spring retry", "Kafka retries too.", "claude-opus-5-5", List.of("spring"), at("2026-11-05", "11:00"));
        add("beta", "kafka in another workspace", "Yes.", "gpt-5.1", List.of("kafka"), at("2026-11-06", "10:00"));
        long starred = add("alpha", "postgres tips", "GIN indexes.", "gpt-5.1", List.of("postgres"), at("2026-11-07", "10:00"));
        assertThat(mvc.put().uri("/api/prompts/{id}/star", starred).exchange()).hasStatusOk();
        long alpha = jdbc.sql("select id from workspace where name = 'alpha'").query(Long.class).single();

        assertThat(days(ok("month", "2026-11", "q", "kafka")))
                .containsExactly(Map.entry("2026-11-05", 2L), Map.entry("2026-11-06", 1L));
        assertThat(days(ok("month", "2026-11", "q", "kafka", "scope", "prompt")))
                .containsExactly(Map.entry("2026-11-05", 1L), Map.entry("2026-11-06", 1L));
        assertThat(days(ok("month", "2026-11", "workspaceId", String.valueOf(alpha))))
                .containsExactly(Map.entry("2026-11-05", 2L), Map.entry("2026-11-07", 1L));
        assertThat(days(ok("month", "2026-11", "model", "gpt-5.1", "tags", "kafka")))
                .containsExactly(Map.entry("2026-11-05", 1L), Map.entry("2026-11-06", 1L));
        assertThat(days(ok("month", "2026-11", "starred", "true"))).containsExactly(Map.entry("2026-11-07", 1L));
        // the dates on screen don't narrow the calendar: they are what a click on it picks
        assertThat(days(ok("month", "2026-11", "from", "2026-11-07", "to", "2026-11-07"))).hasSize(3);
    }

    @Test
    void fuzzyAndRegexSearchesCountTheSameChatsAsTheSearch() {
        add("kafka consumer lag", at("2026-11-05", "10:00"));
        add("postgres vacuum", at("2026-11-06", "10:00"));

        // a typo only matches with the fuzzy threshold that the search sets for its own queries
        assertThat(days(ok("month", "2026-11", "q", "kafak", "mode", "fuzzy")))
                .containsExactly(Map.entry("2026-11-05", 1L));
        assertThat(days(ok("month", "2026-11", "q", "post[a-z]+ vac", "mode", "regex")))
                .containsExactly(Map.entry("2026-11-06", 1L));
        assertThat(calendar("month", "2026-11", "q", "(unclosed", "mode", "regex")).hasStatus4xxClientError();
    }

    @Test
    void previousAndNextJumpOverEmptyMonths() {
        add("summer", at("2026-08-14", "09:00"));
        add("winter", at("2026-12-24", "18:00"));

        var result = ok("month", "2026-10");

        assertThat(days(result)).isEmpty();
        assertThat(readLong(result, "$.total")).isZero();
        assertThat(read(result, "$.previous").toString()).isEqualTo("2026-08-14");
        assertThat(read(result, "$.next").toString()).isEqualTo("2026-12-24");
        assertThat(value(ok("month", "2026-08"), "$.previous")).isNull();
        assertThat(value(ok("month", "2026-12"), "$.next")).isNull();
    }

    @Test
    void withoutAMonthItShowsThisMonth() {
        add("now", LocalDateTime.now());

        var result = ok();

        assertThat(read(result, "$.month").toString()).isEqualTo(YearMonth.now().toString());
        assertThat(readLong(result, "$.total")).isEqualTo(1);
    }

    @Test
    void aMonthThatIsNotYyyyMmIsABadRequestThatSaysHow() {
        for (String month : List.of("2026-13", "december", "2026-1", "2026-12-01")) {
            var result = calendar("month", month);
            assertThat(result).as(month).hasStatus(400);
            assertThat(read(result, "$.detail").toString()).as(month).contains("yyyy-MM");
        }
    }
}
