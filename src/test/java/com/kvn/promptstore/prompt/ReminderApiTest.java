package com.kvn.promptstore.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Reminders: the day its user wants to come back to a chat. From that day on the chat is due: the reminders list shows
 * it first and counts it, for the sidebar. Setting one is not an edit of the chat, and the day travels with it: in
 * backups, and out of Recently deleted and back.
 */
class ReminderApiTest extends ApiTestSupport {

    private long backup(String workspace, String prompt, String response) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", response);
        body.put("source", "chatgpt-import");
        body.put("capturedAt", "2026-12-01T10:00:00Z");
        return readLong(postJson("/api/prompts", body), "$.id");
    }

    private MvcTestResult remind(long id, String on) {
        Map<String, Object> body = new HashMap<>();
        body.put("on", on);
        return putJson("/api/prompts/" + id + "/reminder", body);
    }

    private MvcTestResult forget(long id) {
        return mvc.delete().uri("/api/prompts/{id}/reminder", id).exchange();
    }

    private String remindOnOf(long id) {
        return (String) value(get("/api/prompts/{id}", id), "$.remindOn");
    }

    private static List<Long> ids(MvcTestResult result) {
        return JsonIds.of(list(result, "$.items[*].id"));
    }

    @Test
    void aReminderIsSetChangedAndRemovedWithoutEditingTheChat() {
        long id = backup("alpha", "When will iPhone prices drop?", "Usually in September.");
        String updated = read(get("/api/prompts/{id}", id), "$.updatedAt");
        assertThat(remindOnOf(id)).isNull();

        var set = remind(id, "2026-12-14");
        assertThat(set).hasStatusOk();
        assertThat(readLong(set, "$.id")).isEqualTo(id);
        assertThat((String) read(set, "$.remindOn")).isEqualTo("2026-12-14");
        assertThat(remindOnOf(id)).isEqualTo("2026-12-14");

        assertThat(remind(id, "2027-01-07")).hasStatusOk();
        assertThat(remindOnOf(id)).isEqualTo("2027-01-07");

        assertThat(forget(id)).hasStatus(204);
        assertThat(remindOnOf(id)).isNull();
        assertThat(forget(id)).as("removing it again is fine").hasStatus(204);
        assertThat((String) read(get("/api/prompts/{id}", id), "$.updatedAt")).as("not an edit").isEqualTo(updated);
    }

    @Test
    void aReminderNeedsADayWithinTenYearsAndAChatThatIsThere() {
        long id = backup("alpha", "Renew the TLS certificate", "Run certbot renew.");

        var none = remind(id, null);
        assertThat(none).hasStatus(400);
        assertThat((String) read(none, "$.detail")).contains("day");
        assertThat(remind(id, "next week")).hasStatus(400);
        assertThat(remind(id, "2026-02-30")).hasStatus(400);
        var far = remind(id, LocalDate.now().plusYears(10).plusDays(2).toString());
        assertThat(far).hasStatus(400);
        assertThat((String) read(far, "$.detail")).contains("10 years");
        assertThat(remindOnOf(id)).as("a refused day changes nothing").isNull();
        assertThat(remind(id, LocalDate.now().plusYears(10).toString())).hasStatusOk();

        assertThat(remind(999_999, "2026-12-14")).hasStatus(404);
        assertThat(forget(999_999)).hasStatus(404);
    }

    @Test
    void theRemindersComeDueFirstAndAreCounted() {
        long certificate = backup("alpha", "Renew the TLS certificate", "Run certbot renew.");
        long results = backup("beta", "Check the A/B test results", "Wait two weeks.");
        long kafka = backup("alpha", "Kafka retry strategies", "Use a dead letter topic.");
        backup("alpha", "A chat without a reminder", "Nothing to come back to.");
        remind(certificate, "2026-12-01");
        remind(results, "2026-12-20");
        remind(kafka, "2026-12-07");

        var list = get("/api/prompts/reminders?today=2026-12-07");
        assertThat(list).hasStatusOk();
        assertThat(ids(list)).as("the oldest day first: the due ones lead").containsExactly(certificate, kafka, results);
        assertThat(list(list, "$.items[*].remindOn")).containsExactly("2026-12-01", "2026-12-07", "2026-12-20");
        assertThat(readLong(list, "$.total")).isEqualTo(3);
        assertThat(readLong(list, "$.due")).as("today and before").isEqualTo(2);
        assertThat((String) read(list, "$.items[2].workspace")).isEqualTo("beta");
        assertThat((String) read(list, "$.items[2].promptPreview")).isEqualTo("Check the A/B test results");
        assertThat(value(list, "$.items[0].contents")).as("what's inside, as on every card").isNotNull();
        assertThat(readLong(get("/api/prompts/reminders?today=2000-01-01"), "$.due")).as("counted for the page's day")
                .isZero();

        var kafkaOnly = get("/api/prompts/reminders?today=2026-12-07&q=DEAD letter");
        assertThat(ids(kafkaOnly)).as("words of the answer too, any case").containsExactly(kafka);
        assertThat(readLong(kafkaOnly, "$.total")).isEqualTo(1);

        Map<String, Object> named = new HashMap<>();
        named.put("workspace", "beta");
        named.put("prompt", "Which nodes first?");
        named.put("response", "The workers, one at a time.");
        named.put("conversationId", "k8s-1");
        named.put("conversationTitle", "Kubernetes upgrade");
        long upgrade = readLong(postJson("/api/prompts", named), "$.id");
        remind(upgrade, "2026-12-09");
        assertThat(ids(get("/api/prompts/reminders?today=2026-12-07&q=kubernetes"))).as("the conversation's name too")
                .containsExactly(upgrade);

        var summary = get("/api/prompts/reminders/summary?today=2026-12-07");
        assertThat(readLong(summary, "$.count")).isEqualTo(4);
        assertThat(readLong(summary, "$.due")).isEqualTo(2);
        assertThat(readLong(get("/api/prompts/reminders/summary?today=2026-11-30"), "$.due")).isZero();
        assertThat(readLong(get("/api/prompts/reminders/summary"), "$.count")).as("today: this PC's day")
                .isEqualTo(4);

        assertThat(get("/api/prompts/reminders?today=tomorrow")).hasStatus(400);
    }

    @Test
    void searchResultsShowTheDayOfTheirReminder() {
        long certificate = backup("alpha", "Renew the TLS certificate", "Run certbot renew.");
        long other = backup("alpha", "Which certificate authority?", "Let's Encrypt.");
        remind(certificate, "2026-12-20");

        var found = get("/api/prompts/search?q=certificate&sort=oldest");
        assertThat(ids(found)).containsExactlyInAnyOrder(certificate, other);
        Map<Long, Object> days = new HashMap<>();
        List<Object> remindOn = list(found, "$.items[*].remindOn");
        List<Long> foundIds = ids(found);
        for (int i = 0; i < foundIds.size(); i++) {
            days.put(foundIds.get(i), remindOn.get(i));
        }
        assertThat(days.get(certificate)).isEqualTo("2026-12-20");
        assertThat(days.get(other)).isNull();
    }

    @Test
    void aReminderTravelsWithBackupsAndComesBackFromRecentlyDeleted() {
        long certificate = backup("alpha", "Renew the TLS certificate", "Run certbot renew.");
        long results = backup("beta", "Check the A/B test results", "Wait two weeks.");
        remind(certificate, "2026-12-20");
        remind(results, "2026-12-14");
        MvcTestResult export = mvc.get().uri("/api/backup/export").exchange();
        assertThat(export).hasStatusOk();
        byte[] gz = export.getResponse().getContentAsByteArray();

        // restored into an empty database: the reminders come back
        jdbc.sql("TRUNCATE workspace CASCADE").update();
        assertThat(importBackup(gz)).hasStatusOk();
        certificate = idOf("Renew the TLS certificate");
        results = idOf("Check the A/B test results");
        assertThat(remindOnOf(certificate)).isEqualTo("2026-12-20");
        assertThat(remindOnOf(results)).isEqualTo("2026-12-14");

        // restored over the same chats: a reminder they lost comes back, one moved since stays where it is now
        forget(certificate);
        remind(results, "2027-01-04");
        assertThat(importBackup(gz)).hasStatusOk();
        assertThat(remindOnOf(certificate)).isEqualTo("2026-12-20");
        assertThat(remindOnOf(results)).isEqualTo("2027-01-04");

        // deleted, then brought back from Recently deleted
        assertThat(mvc.delete().uri("/api/prompts/{id}", certificate).exchange()).hasStatus(204);
        assertThat(postJson("/api/trash/restore", Map.of("ids", new ArrayList<>(Arrays.asList(certificate)))))
                .hasStatusOk();
        assertThat(remindOnOf(certificate)).isEqualTo("2026-12-20");
    }

    private MvcTestResult importBackup(byte[] gz) {
        return mvc.post().uri("/api/backup/import").contentType(MediaType.parseMediaType("application/gzip"))
                .content(gz).exchange();
    }

    private long idOf(String prompt) {
        return jdbc.sql("select id from prompt_entry where prompt = ?").param(prompt).query(Long.class).single();
    }

    /** JSON numbers come back as Integer or Long: compare them as longs. */
    private static final class JsonIds {
        static List<Long> of(List<Object> values) {
            return values.stream().map(v -> ((Number) v).longValue()).toList();
        }
    }
}
