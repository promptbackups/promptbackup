package com.kvn.promptstore.recap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import java.time.LocalDateTime;
import java.time.Year;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * "Your 2026 in AI chats": a year of chats from every AI tool, counted on this PC. Every number is about the chats
 * created in that year (local time, as the date filter and the calendar count days), optionally of one workspace.
 */
class RecapApiTest extends ApiTestSupport {

    private int questions;

    private long chat(String workspace, String prompt, String response, String model, String source, List<String> tags,
            String localTime) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", response);
        if (model != null) {
            body.put("model", model);
        }
        body.put("source", source);
        MvcTestResult saved = postJson("/api/prompts", body);
        assertThat(saved).hasStatus(201);
        long id = readLong(saved, "$.id");
        // the time and the topics exactly as given: no tags worked out from the words
        jdbc.sql("update prompt_entry set created_at = :at, tags = cast(:tags as text[]), auto_tags = '{}' where id = :id")
                .param("at", LocalDateTime.parse(localTime).atZone(ZoneId.systemDefault()).toOffsetDateTime())
                .param("tags", tags.toArray(String[]::new)).param("id", id).update();
        return id;
    }

    private long chat(String localTime) {
        return chat("alpha", "Question " + ++questions, "An answer.", null, "manual", List.of(), localTime);
    }

    private void star(long id) {
        assertThat(mvc.put().uri("/api/prompts/{id}/star", id).exchange()).hasStatusOk();
    }

    private void highlight(long id) {
        jdbc.sql("insert into highlight (prompt_id, field, quote, position) values (?, 'response', 'An', 0)").param(id)
                .update();
    }

    private long workspaceOf(long chat) {
        return readLong(get("/api/prompts/{id}", chat), "$.workspaceId");
    }

    private static String local(String localTime) {
        return LocalDateTime.parse(localTime).atZone(ZoneId.systemDefault()).toInstant().toString();
    }

    private MvcTestResult recap(String... params) {
        var request = mvc.get().uri("/api/recap");
        for (int i = 0; i < params.length; i += 2) {
            request = request.param(params[i], params[i + 1]);
        }
        return request.exchange();
    }

    private MvcTestResult ok(String... params) {
        MvcTestResult result = recap(params);
        assertThat(result).hasStatusOk();
        return result;
    }

    private static List<Long> longs(MvcTestResult result, String path) {
        List<Number> values = list(result, path);
        return values.stream().map(Number::longValue).toList();
    }

    private static List<String> names(MvcTestResult result, String path) {
        return list(result, path + "[*].name");
    }

    /** name -> count, in the order listed. */
    private static Map<String, Long> counts(MvcTestResult result, String path) {
        List<String> names = names(result, path);
        List<Long> counts = longs(result, path + "[*].count");
        Map<String, Long> map = new LinkedHashMap<>();
        for (int i = 0; i < names.size(); i++) {
            map.put(names.get(i), counts.get(i));
        }
        return map;
    }

    @Test
    void theYearCountsItsChatsPerMonthWeekdayAndHourOfTheDayInLocalTime() {
        chat("2025-12-31T23:59");
        chat("2026-01-01T00:00");
        chat("2026-01-01T09:30");
        chat("2026-03-15T14:05");
        chat("2026-03-16T14:59");
        chat("2026-07-04T22:10");
        chat("2026-12-31T23:59:59");
        chat("2027-01-01T00:00");

        MvcTestResult result = ok("year", "2026");

        assertThat(readLong(result, "$.year")).isEqualTo(2026);
        assertThat(value(result, "$.workspaceId")).isNull();
        assertThat(readLong(result, "$.total")).isEqualTo(6);
        assertThat(longs(result, "$.months")).containsExactly(2L, 0L, 2L, 0L, 0L, 0L, 1L, 0L, 0L, 0L, 0L, 1L);
        // Monday first: Thursday 1 January (twice) and 31 December, Saturday 4 July, Sunday 15 March, Monday 16 March
        assertThat(longs(result, "$.weekdays")).containsExactly(1L, 0L, 0L, 3L, 0L, 1L, 1L);
        Long[] hours = new Long[24];
        Arrays.fill(hours, 0L);
        hours[0] = 1L;
        hours[9] = 1L;
        hours[14] = 2L;
        hours[22] = 1L;
        hours[23] = 1L;
        assertThat(longs(result, "$.hours")).containsExactly(hours);
        assertThat(readLong(result, "$.previousYear")).isEqualTo(2025);
        assertThat(readLong(result, "$.previousYearTotal")).isEqualTo(1);
        assertThat(readLong(result, "$.nextYear")).isEqualTo(2027);
    }

    @Test
    void activeDaysTheLongestRunOfDaysInARowAndTheBusiestDay() {
        for (String day : List.of("2026-01-30", "2026-01-31", "2026-02-01", "2026-02-02")) {
            chat(day + "T10:00");
        }
        chat("2026-03-10T09:00");
        chat("2026-03-10T12:00");
        chat("2026-03-10T23:30");
        chat("2026-03-11T00:30");
        for (String day : List.of("2026-05-05", "2026-05-06", "2026-05-07", "2026-05-08")) {
            chat(day + "T10:00");
        }
        chat("2026-10-01T08:00");
        chat("2026-10-01T09:00");
        chat("2026-10-01T10:00");

        MvcTestResult result = ok("year", "2026");

        assertThat(readLong(result, "$.activeDays")).isEqualTo(11);
        // two runs of four days in a row (one over the end of a month): the first one counts
        assertThat(readLong(result, "$.longestStreak.days")).isEqualTo(4);
        assertThat(value(result, "$.longestStreak.from")).isEqualTo("2026-01-30");
        assertThat(value(result, "$.longestStreak.to")).isEqualTo("2026-02-02");
        // 10 March and 1 October both have three chats (local days: 00:30 on the 11th is the next day)
        assertThat(value(result, "$.busiestDay.date")).isEqualTo("2026-03-10");
        assertThat(readLong(result, "$.busiestDay.count")).isEqualTo(3);
    }

    @Test
    void everyDayOfTheYearHasItsChatsFromTheFirstOfJanuaryInLocalTime() {
        chat("2027-12-31T23:59:59");
        chat("2028-01-01T00:00");
        chat("2028-01-01T08:15");
        chat("2028-02-29T12:00");
        chat("2028-03-01T00:30");
        chat("2028-12-31T23:59:59");
        chat("2029-01-01T00:00");

        MvcTestResult result = ok("year", "2028");

        // a leap year: 366 days, 1 January first, 29 February the 60th day, 1 March the 61st, 31 December the last
        List<Long> days = longs(result, "$.days");
        assertThat(days).hasSize(366);
        assertThat(days.get(0)).isEqualTo(2);
        assertThat(days.get(59)).isEqualTo(1);
        assertThat(days.get(60)).isEqualTo(1);
        assertThat(days.get(365)).isEqualTo(1);
        assertThat(days.stream().mapToLong(Long::longValue).sum()).isEqualTo(readLong(result, "$.total")).isEqualTo(5);
        // a year of 365 days ends with its own last day's chat
        assertThat(longs(ok("year", "2027"), "$.days")).hasSize(365).endsWith(1L);
    }

    @Test
    void theToolsModelsWorkspacesAndTopicsOfTheYearComeMostUsedFirst() {
        long alpha = chat("alpha", "Alpha question 1", "An answer.", "claude-opus-5-5", "claude-code-mcp",
                List.of("kafka", "java"), "2026-02-01T10:00");
        chat("alpha", "Alpha question 2", "An answer.", "claude-opus-5-5", "claude-code-mcp", List.of("kafka", "java"),
                "2026-02-02T10:00");
        chat("alpha", "Alpha question 3", "An answer.", "claude-opus-5-5", "claude-code-mcp", List.of("kafka", "java"),
                "2026-02-03T10:00");
        chat("beta", "Beta question 1", "An answer.", "gpt-5", "chrome-extension", List.of("kafka"), "2026-04-01T10:00");
        chat("beta", "Beta question 2", "An answer.", "gpt-5", "chrome-extension", List.of("kafka"), "2026-04-02T10:00");
        chat("gamma", "Gamma question", "An answer.", null, "manual", List.of("python"), "2026-06-01T10:00");
        chat("delta", "Last year's question", "An answer.", "gemini-3-pro", "copilot-mcp", List.of("rust"),
                "2025-06-01T10:00");

        MvcTestResult result = ok("year", "2026");

        assertThat(counts(result, "$.tools")).containsExactly(entry("claude-code-mcp", 3L),
                entry("chrome-extension", 2L), entry("manual", 1L));
        // a chat saved without a model has none to count
        assertThat(counts(result, "$.models")).containsExactly(entry("claude-opus-5-5", 3L), entry("gpt-5", 2L));
        assertThat(readLong(result, "$.modelCount")).isEqualTo(2);
        assertThat(counts(result, "$.workspaces")).containsExactly(entry("alpha", 3L), entry("beta", 2L),
                entry("gamma", 1L));
        assertThat(readLong(result, "$.workspaces[0].id")).isEqualTo(workspaceOf(alpha));
        assertThat(readLong(result, "$.workspaceCount")).isEqualTo(3);
        assertThat(counts(result, "$.topics")).containsExactly(entry("kafka", 5L), entry("java", 3L),
                entry("python", 1L));
    }

    @Test
    void theFiveMostUsedModelsAndWorkspacesAndTheTenMostCommonTopicsAreListedAndAllAreCounted() {
        for (int i = 1; i <= 7; i++) {
            for (int j = 0; j < i; j++) {
                chat("w" + i, "Question " + ++questions, "An answer.", "m" + i, "manual", List.of("t" + i, "u" + i),
                        "2026-05-01T10:00");
            }
        }

        MvcTestResult result = ok("year", "2026");

        assertThat(readLong(result, "$.total")).isEqualTo(28);
        assertThat(names(result, "$.models")).containsExactly("m7", "m6", "m5", "m4", "m3");
        assertThat(readLong(result, "$.modelCount")).isEqualTo(7);
        assertThat(names(result, "$.workspaces")).containsExactly("w7", "w6", "w5", "w4", "w3");
        assertThat(readLong(result, "$.workspaceCount")).isEqualTo(7);
        // as many chats: A to Z
        assertThat(names(result, "$.topics")).containsExactly("t7", "u7", "t6", "u6", "t5", "u5", "t4", "u4", "t3",
                "u3");
    }

    @Test
    void theCodeOfTheYearsAnswersCountsEveryBlockAndNamesItsLanguagesButPlainText() {
        chat("alpha", "Show me some loops", "```java\nfor (;;) {}\n```\n\nand\n\n```java\nwhile (true) {}\n```\n\n"
                + "```python\nwhile True: pass\n```\n", "gpt-5", "manual", List.of(), "2026-03-01T10:00");
        chat("alpha", "And one more", "```java\ndo {} while (true);\n```\n\n```\nplain text\n```\n", "gpt-5", "manual",
                List.of(), "2026-03-02T10:00");
        chat("alpha", "Last year's loop", "```rust\nloop {}\n```\n", "gpt-5", "manual", List.of(), "2025-03-01T10:00");

        MvcTestResult result = ok("year", "2026");

        assertThat(readLong(result, "$.code.blocks")).isEqualTo(5);
        assertThat(counts(result, "$.code.languages")).containsExactly(entry("java", 3L), entry("python", 1L));
        assertThat(readLong(result, "$.code.languageCount")).isEqualTo(2);
    }

    @Test
    void theStarsHighlightsFirstQuestionAndMostAskedQuestionOfTheYear() {
        long lastYear = chat("alpha", "How do I retry a failed Kafka consumer?", "Old answer.", "gpt-5", "manual",
                List.of(), "2025-11-01T10:00");
        long first = chat("alpha", "Where do I start?", "Here.", "gpt-5", "manual", List.of(), "2026-01-02T08:00");
        long asked1 = chat("alpha", "How do I retry a failed Kafka consumer?", "Seek back.", "gpt-5", "manual",
                List.of(), "2026-02-01T10:00");
        long asked2 = chat("beta", "  how do I retry a FAILED\nKafka   consumer?\n", "Use a retry topic.",
                "claude-opus-5-5", "claude-code-mcp", List.of(), "2026-03-01T10:00");
        long asked3 = chat("alpha", "How do I retry a failed Kafka consumer ?", "Pause, then resume.", "gpt-5",
                "manual", List.of(), "2026-04-01T10:00");
        chat("alpha", "What is a Kafka consumer group?", "A group.", "gpt-5", "manual", List.of(), "2026-05-01T10:00");
        chat("alpha", "What is a Kafka consumer group?", "Consumers sharing the partitions.", "gpt-5", "manual",
                List.of(), "2026-05-02T10:00");
        for (int i = 1; i <= 4; i++) {
            chat("alpha", "continue", "More " + i + ".", "gpt-5", "manual", List.of(), "2026-06-0" + i + "T10:00");
        }
        star(first);
        star(asked2);
        star(lastYear);
        highlight(asked1);
        highlight(asked3);
        highlight(lastYear);

        MvcTestResult result = ok("year", "2026");

        assertThat(readLong(result, "$.starred")).isEqualTo(2);
        assertThat(readLong(result, "$.highlights")).isEqualTo(2);
        assertThat(readLong(result, "$.first.id")).isEqualTo(first);
        assertThat(value(result, "$.first.prompt")).isEqualTo("Where do I start?");
        assertThat(value(result, "$.first.createdAt")).isEqualTo(local("2026-01-02T08:00"));
        // asked three times this year, whatever the case and spacing; "continue" is too short to be one question
        assertThat(readLong(result, "$.mostAsked.times")).isEqualTo(3);
        assertThat(readLong(result, "$.mostAsked.id")).isEqualTo(asked3); // the last time it was asked
        assertThat(value(result, "$.mostAsked.prompt")).isEqualTo("How do I retry a failed Kafka consumer ?");
    }

    @Test
    void aWorkspacesRecapCountsOnlyItsOwnChats() {
        long alphaFirst = chat("alpha", "a".repeat(400), "```sql\nselect 1;\n```\n", "gpt-5", "chrome-extension",
                List.of("sql"), "2026-02-01T10:00");
        long alphaAsked1 = chat("alpha", "Which index fits this query best?", "A B-tree.", "gpt-5", "chrome-extension",
                List.of("sql"), "2026-03-01T10:00");
        long alphaAsked2 = chat("alpha", "Which index fits this query best?", "A GIN index.", "gpt-5",
                "chrome-extension", List.of("sql"), "2026-03-02T10:00");
        chat("alpha", "An older question", "An answer.", "gpt-5", "chrome-extension", List.of(), "2024-05-01T10:00");
        long betaFirst = chat("beta", "Beta's first question", "```java\nint x;\n```\n", "claude-opus-5-5",
                "claude-code-mcp", List.of("java"), "2026-01-01T10:00");
        for (int i = 1; i <= 3; i++) {
            chat("beta", "Which index fits this query best?", "Beta's answer " + i + ".", "claude-opus-5-5",
                    "claude-code-mcp", List.of("java"), "2026-04-0" + i + "T10:00");
        }
        chat("beta", "A question from next year", "An answer.", "claude-opus-5-5", "claude-code-mcp", List.of(),
                "2027-01-05T10:00");
        chat("beta", "A question from last year", "An answer.", "claude-opus-5-5", "claude-code-mcp", List.of(),
                "2025-01-05T10:00");
        star(alphaAsked1);
        star(betaFirst);
        highlight(alphaAsked2);
        highlight(betaFirst);
        long alpha = workspaceOf(alphaFirst);

        MvcTestResult result = ok("year", "2026", "workspaceId", String.valueOf(alpha));

        assertThat(readLong(result, "$.workspaceId")).isEqualTo(alpha);
        assertThat(readLong(result, "$.total")).isEqualTo(3);
        assertThat(counts(result, "$.tools")).containsExactly(entry("chrome-extension", 3L));
        assertThat(counts(result, "$.models")).containsExactly(entry("gpt-5", 3L));
        assertThat(counts(result, "$.workspaces")).containsExactly(entry("alpha", 3L));
        assertThat(readLong(result, "$.workspaceCount")).isEqualTo(1);
        assertThat(counts(result, "$.topics")).containsExactly(entry("sql", 3L));
        assertThat(readLong(result, "$.code.blocks")).isEqualTo(1);
        assertThat(counts(result, "$.code.languages")).containsExactly(entry("sql", 1L));
        assertThat(readLong(result, "$.starred")).isEqualTo(1);
        assertThat(readLong(result, "$.highlights")).isEqualTo(1);
        assertThat(readLong(result, "$.first.id")).isEqualTo(alphaFirst);
        // a long question is cut as the list cuts it
        String firstPrompt = read(result, "$.first.prompt");
        assertThat(firstPrompt).startsWith("a".repeat(300)).endsWith("…").hasSizeLessThan(305);
        // beta asked it three more times: not this workspace's
        assertThat(readLong(result, "$.mostAsked.times")).isEqualTo(2);
        assertThat(readLong(result, "$.mostAsked.id")).isEqualTo(alphaAsked2);
        // the nearest years with chats of this workspace: beta's 2025 and 2027 chats are not alpha's
        assertThat(readLong(result, "$.previousYear")).isEqualTo(2024);
        assertThat(readLong(result, "$.previousYearTotal")).isZero();
        assertThat(value(result, "$.nextYear")).isNull();
    }

    @Test
    void theYearsBeforeAndAfterAreTheNearestWithChatsAndAYearWithoutChatsIsEmpty() {
        chat("2023-06-01T10:00");
        chat("alpha", "Which index fits this query best?", "A B-tree.", null, "manual", List.of(), "2026-06-01T10:00");

        MvcTestResult y2026 = ok("year", "2026");
        assertThat(readLong(y2026, "$.previousYear")).isEqualTo(2023);
        assertThat(readLong(y2026, "$.previousYearTotal")).isZero(); // 2025 had none
        assertThat(value(y2026, "$.nextYear")).isNull();
        assertThat(value(y2026, "$.mostAsked")).isNull(); // no question was asked twice

        MvcTestResult y2023 = ok("year", "2023");
        assertThat(value(y2023, "$.previousYear")).isNull();
        assertThat(readLong(y2023, "$.nextYear")).isEqualTo(2026);

        MvcTestResult empty = ok("year", "2024");
        assertThat(readLong(empty, "$.total")).isZero();
        assertThat(longs(empty, "$.months")).hasSize(12).containsOnly(0L);
        assertThat(longs(empty, "$.weekdays")).hasSize(7).containsOnly(0L);
        assertThat(longs(empty, "$.hours")).hasSize(24).containsOnly(0L);
        assertThat(longs(empty, "$.days")).hasSize(366).containsOnly(0L); // 2024 had a 29 February
        assertThat(readLong(empty, "$.activeDays")).isZero();
        assertThat(value(empty, "$.longestStreak")).isNull();
        assertThat(value(empty, "$.busiestDay")).isNull();
        assertThat(value(empty, "$.first")).isNull();
        assertThat(value(empty, "$.mostAsked")).isNull();
        assertThat(names(empty, "$.tools")).isEmpty();
        assertThat(names(empty, "$.models")).isEmpty();
        assertThat(names(empty, "$.workspaces")).isEmpty();
        assertThat(names(empty, "$.topics")).isEmpty();
        assertThat(readLong(empty, "$.code.blocks")).isZero();
        assertThat(readLong(empty, "$.starred")).isZero();
        assertThat(readLong(empty, "$.highlights")).isZero();
        assertThat(readLong(empty, "$.previousYear")).isEqualTo(2023);
        assertThat(readLong(empty, "$.nextYear")).isEqualTo(2026);
    }

    @Test
    void theYearIsThisYearWhenNoneIsGivenAndMustBeAYear() {
        assertThat(readLong(ok(), "$.year")).isEqualTo(Year.now(ZoneId.systemDefault()).getValue());
        for (String bad : List.of("abc", "0", "10000", "2026.5", "-1")) {
            MvcTestResult refused = recap("year", bad);
            assertThat(refused).as(bad).hasStatus(400);
            String detail = read(refused, "$.detail");
            assertThat(detail).startsWith("Invalid year");
        }
    }
}
