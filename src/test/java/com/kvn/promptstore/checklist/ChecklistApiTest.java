package com.kvn.promptstore.checklist;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Checklists: the to-do lists AI tools write in their answers, ticked off here and found again in one list. A tick is
 * kept beside the answer (the answer itself stays as it was saved, and the tick is not an edit); it names its item by
 * its words, so an edit that moves the item takes the tick along and one that removes it drops the tick. Answers saved
 * before this existed are read in the background; backups and Recently deleted keep the ticks.
 */
class ChecklistApiTest extends ApiTestSupport {

    private static final String PLAN = """
            Here is the plan:

            - [ ] Buy seeds
            - [x] Dig the bed
            - [ ] Sow the beans

            ```text
            - [ ] not a step: an example in a code block
            ```
            """;

    private long answer(String workspace, String prompt, String response, String at) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", response);
        body.put("capturedAt", at);
        MvcTestResult saved = postJson("/api/prompts", body);
        assertThat(saved).hasStatus(201);
        return readLong(saved, "$.id");
    }

    private long plan() {
        return answer("garden", "Plan the beds", PLAN, "2026-12-01T09:00:00Z");
    }

    private MvcTestResult checklist(long id) {
        return get("/api/prompts/{id}/checklist", id);
    }

    private String key(long id, int position) {
        return read(checklist(id), "$.items[" + position + "].key");
    }

    private MvcTestResult tick(long id, int position, String key, boolean done) {
        return putJson("/api/prompts/" + id + "/checklist/" + position, Map.of("key", key, "done", done));
    }

    private MvcTestResult tick(long id, int position, boolean done) {
        return tick(id, position, key(id, position), done);
    }

    private List<Boolean> done(long id) {
        return list(checklist(id), "$.items[*].done");
    }

    /** {@code query} is a URI template: search text goes in {@code vars}, so it is encoded once. */
    private MvcTestResult checklists(String query, Object... vars) {
        MvcTestResult result = get("/api/checklists" + query, vars);
        assertThat(result).hasStatusOk();
        return result;
    }

    private List<Number> listed(String query, Object... vars) {
        return list(checklists(query, vars), "$.items[*].id");
    }

    private MvcTestResult summary() {
        MvcTestResult result = get("/api/checklists/summary");
        assertThat(result).hasStatusOk();
        return result;
    }

    private ChecklistService service() {
        return getBean(ChecklistService.class);
    }

    private void importBackup(byte[] gz) {
        assertThat(mvc.post().uri("/api/backup/import").contentType(MediaType.parseMediaType("application/gzip"))
                .content(gz).exchange()).hasStatusOk();
    }

    @Test
    void savingAnAnswerReadsItsChecklist() {
        long id = plan();
        long none = answer("garden", "What is mulch?", "A layer on the soil.\n\n- not a checklist", null);

        MvcTestResult result = checklist(id);
        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.id")).isEqualTo(id);
        assertThat(readLong(result, "$.total")).isEqualTo(3);
        assertThat(readLong(result, "$.open")).isEqualTo(2);
        assertThat(list(result, "$.items[*].text")).containsExactly("Buy seeds", "Dig the bed", "Sow the beans");
        assertThat(list(result, "$.items[*].done")).containsExactly(false, true, false);
        assertThat(list(result, "$.items[*].position")).containsExactly(0, 1, 2);
        assertThat(ApiTestSupport.<String>list(result, "$.items[*].key")).allMatch(k -> k.matches("[0-9a-f]{8}"));

        assertThat(readLong(checklist(none), "$.total")).isZero();
        assertThat(list(checklist(none), "$.items")).isEmpty();
        assertThat(checklist(999_999)).hasStatus(404);
    }

    @Test
    void tickingAnItemKeepsTheAnswerAsItWasSaved() {
        long id = plan();
        String updated = read(get("/api/prompts/{id}", id), "$.updatedAt");

        MvcTestResult ticked = tick(id, 0, true);
        assertThat(ticked).hasStatusOk();
        assertThat(readLong(ticked, "$.position")).isZero();
        assertThat((Boolean) read(ticked, "$.done")).isTrue();
        assertThat(readLong(ticked, "$.open")).isEqualTo(1);
        assertThat(readLong(ticked, "$.total")).isEqualTo(3);
        assertThat(done(id)).containsExactly(true, true, false);

        MvcTestResult chat = get("/api/prompts/{id}", id);
        assertThat((String) read(chat, "$.response")).as("the answer, byte for byte").isEqualTo(PLAN);
        assertThat((String) read(chat, "$.updatedAt")).as("not an edit").isEqualTo(updated);

        assertThat(readLong(tick(id, 1, false), "$.open")).as("the AI's own tick taken off here").isEqualTo(2);
        assertThat(done(id)).containsExactly(true, false, false);
        assertThat(readLong(tick(id, 0, false), "$.open")).isEqualTo(3);
        assertThat(jdbc.sql("select jsonb_array_length(checklist_ticks) from prompt_entry where id = ?").param(id)
                .query(Integer.class).single()).as("ticked back as written: nothing to keep for it").isEqualTo(1);
        assertThat(readLong(tick(id, 1, true), "$.open")).isEqualTo(2);
        assertThat(jdbc.sql("select checklist_ticks is null from prompt_entry where id = ?").param(id)
                .query(Boolean.class).single()).as("every item as the answer wrote it again").isTrue();
    }

    @Test
    void aTickNamesItsItemByItsWords() {
        long id = plan();

        assertThat(tick(id, 7, "abcdef12", true)).as("no such item").hasStatus(404);
        assertThat(tick(id, 0, "00000000", true)).as("the item at that place has other words now").hasStatus(409);
        assertThat(tick(999_999, 0, "abcdef12", true)).hasStatus(404);
        assertThat(mvc.put().uri("/api/prompts/{id}/checklist/0", id).exchange()).hasStatus(400);
        assertThat(putJson("/api/prompts/" + id + "/checklist/0", Map.of("done", true))).hasStatus(400);
        assertThat(done(id)).containsExactly(false, true, false);
    }

    @Test
    void editingTheAnswerKeepsTheTicksOfTheItemsStillInIt() {
        long id = plan();
        tick(id, 2, true); // Sow the beans
        tick(id, 0, true); // Buy seeds

        Map<String, Object> edit = Map.of("response",
                "- [ ] Order compost\n- [ ] Buy seeds, early\n- [x] Dig the bed\n- [ ] Sow the beans\n");
        assertThat(putJson("/api/prompts/" + id, edit)).hasStatusOk();
        MvcTestResult result = checklist(id);
        assertThat(list(result, "$.items[*].text"))
                .containsExactly("Order compost", "Buy seeds, early", "Dig the bed", "Sow the beans");
        assertThat(list(result, "$.items[*].done")).as("the moved item keeps its tick; the reworded one is open")
                .containsExactly(false, false, true, true);
        assertThat(readLong(result, "$.open")).isEqualTo(2);
        assertThat(readLong(get("/api/checklists/summary"), "$.open")).isEqualTo(2);

        assertThat(putJson("/api/prompts/" + id, Map.of("response", "- [ ] Order compost\n- [x] Dig the bed\n")))
                .hasStatusOk();
        assertThat(putJson("/api/prompts/" + id, Map.of("response",
                "- [ ] Order compost\n- [x] Dig the bed\n- [ ] Sow the beans\n"))).hasStatusOk();
        assertThat(done(id)).as("a tick goes with its item: back again, it starts open").containsExactly(false, true,
                false);
    }

    @Test
    void theChecklistsListShowsTheAnswersWithItemsLeftNewestFirst() {
        long beds = plan();
        long greenhouse = answer("garden", "Plan the greenhouse", "- [ ] Fix the vent\n- [ ] Paint the frame",
                "2026-12-03T09:00:00Z");
        long shed = answer("allotment", "Plan the shed", "- [x] Roof felt", "2026-12-02T09:00:00Z");
        answer("garden", "What is mulch?", "A layer on the soil.", "2026-12-04T09:00:00Z");
        long allotment = jdbc.sql("select id from workspace where name = 'allotment'").query(Long.class).single();

        MvcTestResult open = checklists("");
        assertThat(list(open, "$.items[*].id")).containsExactly((int) greenhouse, (int) beds);
        assertThat(readLong(open, "$.total")).isEqualTo(2);
        assertThat((String) read(open, "$.items[0].question")).isEqualTo("Plan the greenhouse");
        assertThat((String) read(open, "$.items[0].workspace")).isEqualTo("garden");
        assertThat(readLong(open, "$.items[0].open")).isEqualTo(2);
        assertThat(readLong(open, "$.items[1].total")).isEqualTo(3);
        assertThat(list(open, "$.items[1].items[*].text")).containsExactly("Buy seeds", "Dig the bed", "Sow the beans");
        assertThat(list(open, "$.items[1].items[*].done")).containsExactly(false, true, false);

        assertThat(listed("?state=all")).containsExactly((int) greenhouse, (int) shed, (int) beds);
        assertThat(listed("?state=all&workspaceId={ws}", allotment)).containsExactly((int) shed);
        assertThat(listed("?q={q}", "GREENHOUSE")).as("words of the question, any case").containsExactly((int) greenhouse);
        assertThat(listed("?q={q}", "vent")).as("words of the answer").containsExactly((int) greenhouse);
        assertThat(listed("?q={q}", "vent beds")).isEmpty();

        MvcTestResult counts = summary();
        assertThat(readLong(counts, "$.open")).as("items left to do").isEqualTo(4);
        assertThat(readLong(counts, "$.answers")).as("answers with items left").isEqualTo(2);
        assertThat(readLong(counts, "$.total")).as("answers with a checklist").isEqualTo(3);
        assertThat(readLong(counts, "$.pending")).isZero();

        tick(greenhouse, 0, true);
        tick(greenhouse, 1, true);
        assertThat(listed("")).containsExactly((int) beds);
        assertThat(readLong(summary(), "$.open")).isEqualTo(2);
        assertThat(readLong(summary(), "$.answers")).isEqualTo(1);
    }

    @Test
    void theListGoesPageByPage() {
        for (int day = 1; day <= 5; day++) {
            answer("garden", "Plan for day " + day, "- [ ] Step of day " + day, "2026-12-0" + day + "T09:00:00Z");
        }
        MvcTestResult second = checklists("?page=1&size=2");
        assertThat(list(second, "$.items[*].question")).containsExactly("Plan for day 3", "Plan for day 2");
        assertThat(readLong(second, "$.total")).isEqualTo(5);
        MvcTestResult last = checklists("?page=2&size=2");
        assertThat(list(last, "$.items[*].question")).containsExactly("Plan for day 1");
        assertThat(readLong(last, "$.total")).as("counted on the last page too").isEqualTo(5);
        assertThat(get("/api/checklists?size=0")).hasStatus(400);
    }

    @Test
    void answersSavedBeforeChecklistsExistedAreReadInTheBackground() {
        long id = plan();
        jdbc.sql("update prompt_entry set checklist_items = 0, checklist_open = 0, checklist_version = 0 where id = ?")
                .param(id).update(); // as the update leaves an older answer

        assertThat(readLong(summary(), "$.total")).isZero();
        assertThat(readLong(summary(), "$.pending")).isEqualTo(1);
        assertThat(listed("")).isEmpty();
        assertThat(done(id)).as("an open chat reads its checklist at once").containsExactly(false, true, false);

        assertThat(service().countPending(200)).isEqualTo(1);
        assertThat(readLong(summary(), "$.pending")).isZero();
        assertThat(readLong(summary(), "$.open")).isEqualTo(2);
        assertThat(listed("")).containsExactly((int) id);
        assertThat(service().countPending(200)).isZero();
    }

    @Test
    void aBackupKeepsTheTicksAndARestoreNeverUndoesOneMadeHere() throws Exception {
        long id = plan();
        tick(id, 0, true);
        byte[] gz = mvc.get().uri("/api/backup/export").exchange().getResponse().getContentAsByteArray();

        jdbc.sql("TRUNCATE workspace CASCADE").update();
        importBackup(gz);
        service().countPending(200);
        long restored = jdbc.sql("select id from prompt_entry").query(Long.class).single();
        assertThat(done(restored)).containsExactly(true, true, false);
        assertThat(listed("")).containsExactly((int) restored);
        assertThat(readLong(summary(), "$.open")).isEqualTo(1);

        tick(restored, 2, true); // ticked here since that backup
        importBackup(gz);
        service().countPending(200);
        assertThat(done(restored)).as("the ticks made here stay").containsExactly(true, true, true);

        tick(restored, 0, false);
        tick(restored, 2, false); // nothing ticked here any more: the backup's ticks come back with it
        importBackup(gz);
        service().countPending(200);
        assertThat(done(restored)).containsExactly(true, true, false);
        assertThat(readLong(summary(), "$.open")).isEqualTo(1);
    }

    @Test
    void aChatDeletedAndBroughtBackKeepsItsTicks() {
        long id = plan();
        tick(id, 0, true);
        assertThat(postJson("/api/prompts/bulk-delete", Map.of("ids", List.of(id)))).hasStatusOk();
        assertThat(listed("?state=all")).as("a deleted chat is not listed").isEmpty();
        assertThat(readLong(summary(), "$.total")).isZero();

        assertThat(postJson("/api/trash/restore", Map.of("ids", List.of(id)))).hasStatusOk();
        assertThat(done(id)).containsExactly(true, true, false);
        assertThat(listed("")).containsExactly((int) id);
        assertThat(readLong(summary(), "$.open")).isEqualTo(1);
    }

    @Test
    void noTickOfAVeryLongAnswerIsLostWhenItIsCountedAgainOrAnotherItemIsTicked() throws Exception {
        // re-review: the items after the first 8,000,000 characters aren't read, and their ticks (from a backup, or
        // made before that limit) were dropped when the answer was counted in the background or an item was ticked
        String answer = "- [ ] first\n" + "x".repeat(com.kvn.promptstore.support.Batches.MAX_CHARS)
                + "\n- [ ] second\n- [ ] third\n";
        long id = answer("garden", "A very long plan", answer, "2026-12-01T09:00:00Z");
        java.time.Instant at = java.time.Instant.parse("2026-12-10T09:00:00Z");
        String past = json.writeValueAsString(List.of(new ChecklistTick(1, Checklists.key("second"), true, at),
                new ChecklistTick(2, Checklists.key("third"), true, at)));
        jdbc.sql("update prompt_entry set checklist_ticks = cast(? as jsonb), checklist_version = 0 where id = ?")
                .params(past, id).update();

        service().countPending(10);
        assertThat(ticked(id)).as("counted again in the background").containsExactly(1, 2);
        assertThat(tick(id, 0, true)).hasStatusOk();
        assertThat(ticked(id)).as("the first item ticked").containsExactly(0, 1, 2);
    }

    /** The places of the answer's ticks, as stored. */
    private List<Integer> ticked(long id) {
        return jdbc.sql("select (t->>'position')::int from prompt_entry, jsonb_array_elements(checklist_ticks) t "
                + "where id = ? order by 1").param(id).query(Integer.class).list();
    }
}
