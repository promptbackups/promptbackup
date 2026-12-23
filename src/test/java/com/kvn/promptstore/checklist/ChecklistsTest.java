package com.kvn.promptstore.checklist;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Reading the checklists of an answer ("- [ ] step", "1. [x] step") the way the answer view draws their boxes, in the
 * same order, so the Nth box on the page is the Nth item here; and the person's ticks, kept beside the answer.
 */
class ChecklistsTest {

    private static final Instant AT = Instant.parse("2026-12-10T09:00:00Z");

    private static List<String> texts(String answer) {
        return Checklists.read(answer).stream().map(Checklists.Item::text).toList();
    }

    private static ChecklistTick tick(int position, String words, boolean done) {
        return new ChecklistTick(position, Checklists.key(words), done, AT);
    }

    @Test
    void anAiToolsTickKeepsItsNameThroughAnEditAndABackupAndAUsersTickIsWrittenAsBefore() {
        List<Checklists.Item> items = Checklists.read("- [ ] Buy seeds\n- [ ] Sow the beans\n");
        List<ChecklistTick> ticks = Checklists.set(items, List.of(), 1, true, AT, "Claude Code");
        assertThat(ticks).extracting(ChecklistTick::by).containsExactly("Claude Code");
        assertThat(Checklists.applied(items, ticks)).extracting(t -> t == null ? null : t.by())
                .containsExactly(null, "Claude Code");

        List<Checklists.Item> edited = Checklists.read("- [ ] Plan it\n- [ ] Buy seeds\n- [ ] Sow the beans\n");
        List<ChecklistTick> carried = Checklists.carry(edited, ticks);
        assertThat(carried).extracting(ChecklistTick::position, ChecklistTick::by)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(2, "Claude Code"));
        assertThat(Checklists.set(edited, carried, 2, true, AT)).as("the user ticks it again: the user's tick now")
                .extracting(ChecklistTick::by).containsOnlyNulls();

        String key = Checklists.key("Buy seeds");
        assertThat(Checklists.clean(List.of(new ChecklistTick(0, key, true, AT, "  Claude\n Code  "))))
                .extracting(ChecklistTick::by).containsExactly("Claude Code");
        assertThat(Checklists.clean(List.of(new ChecklistTick(0, key, true, AT, "x".repeat(100))))).first()
                .extracting(t -> t.by().length()).isEqualTo(Checklists.BY_CHARS);
        assertThat(Checklists.clean(List.of(new ChecklistTick(0, key, true, AT, " \n ")))).first()
                .extracting(ChecklistTick::by).isNull();

        tools.jackson.databind.json.JsonMapper json = tools.jackson.databind.json.JsonMapper.builder().build();
        assertThat(json.writeValueAsString(tick(0, "Buy seeds", true))).as("a user's tick, as stored before")
                .doesNotContain("by");
        String byAi = json.writeValueAsString(ticks.getFirst());
        assertThat(byAi).contains("\"by\":\"Claude Code\"");
        assertThat(json.readValue(byAi, ChecklistTick.class)).isEqualTo(ticks.getFirst());
        assertThat(json.readValue("{\"position\":0,\"key\":\"" + key + "\",\"done\":true,\"at\":\"2026-12-10T09:00:00Z\"}",
                ChecklistTick.class)).as("a tick from before").isEqualTo(tick(0, "Buy seeds", true));
    }

    @Test
    void readsEveryKindOfChecklistItemInTheOrderTheyAreDrawn() {
        String answer = """
                Plan:
                - [ ] Buy seeds
                * [x] Dig the bed
                + [X] Water it
                1. [ ] Sow the beans
                2) [ ] Mulch
                  - [ ] Straw, not hay
                > - [ ] Quoted step
                > > 3. [x] Deeper quote
                """;
        List<Checklists.Item> items = Checklists.read(answer);

        assertThat(items).extracting(Checklists.Item::text).containsExactly("Buy seeds", "Dig the bed", "Water it",
                "Sow the beans", "Mulch", "Straw, not hay", "Quoted step", "Deeper quote");
        assertThat(items).extracting(Checklists.Item::written)
                .containsExactly(false, true, true, false, false, false, false, true);
        assertThat(items).extracting(Checklists.Item::position).containsExactly(0, 1, 2, 3, 4, 5, 6, 7);
        assertThat(items).extracting(Checklists.Item::key).allMatch(k -> k.matches("[0-9a-f]{8}"));
    }

    @Test
    void leavesOutWhatIsNotAChecklistItem() {
        String answer = """
                ```markdown
                - [ ] inside a fence
                ```
                ~~~
                - [ ] inside a tilde fence
                ~~~
                  ```
                  - [ ] inside an indented fence
                  ```
                - [] no space in the box
                -[ ] no space after the bullet
                - [ ]no space after the box
                [ ] no bullet
                | - [ ] in a table |
                # - [ ] a heading
                ``` not a fence `here`
                - [ ] after a line that only looks like a fence
                """;
        assertThat(texts(answer)).containsExactly("after a line that only looks like a fence");
    }

    @Test
    void aFenceLeftOpenRunsToTheEndAndOnlyItsOwnKindClosesIt() {
        assertThat(texts("- [ ] before\n```\n- [ ] never closed")).containsExactly("before");
        assertThat(texts("````\n```\n- [ ] still code\n````\n- [ ] after")).containsExactly("after");
        assertThat(texts("~~~\n```\n- [ ] still code\n~~~\n- [ ] after")).containsExactly("after");
        assertThat(texts("> ```\n> - [ ] quoted code\n> ```\n> - [ ] quoted step")).containsExactly("quoted step");
        assertThat(texts("> ```\n> - [ ] quoted code\n\n- [ ] after the quote"))
                .as("a quote that ends takes its open code block with it").containsExactly("after the quote");
        assertThat(texts("> ```\n- [ ] after the quote, at once")).containsExactly("after the quote, at once");
        assertThat(texts("> ```\nlazy line of the quote\n- [ ] a step\n> ```\n> - [ ] code again"))
                .as("a line without its mark goes on in the quote, unless it starts a list: that ends the quote")
                .containsExactly("a step");
    }

    @Test
    void readsWindowsLineEndingsAndTabs() {
        List<Checklists.Item> items = Checklists.read("- [ ] one\r\n\t- [x] two\r\n3. [ ]\tthree\r\n");
        assertThat(items).extracting(Checklists.Item::text).containsExactly("one", "two", "three");
        assertThat(items).extracting(Checklists.Item::written).containsExactly(false, true, false);
    }

    @Test
    void anEmptyItemCountsSoThePlacesMatchTheBoxes() {
        assertThat(texts("- [ ]\n- [ ]   \n- [ ] three")).containsExactly("", "", "three");
    }

    @Test
    void anAnswerWithoutAChecklistHasNoItems() {
        assertThat(Checklists.read("Just words.\n\n- a list\n- without boxes")).isEmpty();
        assertThat(Checklists.read("")).isEmpty();
        assertThat(Checklists.read(null)).isEmpty();
    }

    @Test
    void longWordsAreCutButTheirKeyNamesThemWhole() {
        String a = "x".repeat(400) + "a";
        String b = "x".repeat(400) + "b";
        List<Checklists.Item> items = Checklists.read("- [ ] " + a + "\n- [ ] " + b);

        assertThat(items).extracting(i -> i.text().codePointCount(0, i.text().length()))
                .containsExactly(Checklists.TEXT_CHARS, Checklists.TEXT_CHARS);
        assertThat(items.get(0).key()).isEqualTo(Checklists.key(a)).isNotEqualTo(items.get(1).key());
        String emoji = "🌱".repeat(Checklists.TEXT_CHARS + 5);
        assertThat(texts("- [ ] " + emoji)).containsExactly("🌱".repeat(Checklists.TEXT_CHARS));
    }

    @Test
    void anAnswerWithTooManyItemsIsReadUpToTheLimit() {
        assertThat(Checklists.read("- [ ] step\n".repeat(Checklists.MAX_ITEMS + 5))).hasSize(Checklists.MAX_ITEMS);
    }

    @Test
    void theKeyNamesTheWordsWithoutTheSpaceAfterThem() {
        assertThat(Checklists.key("Buy seeds")).isEqualTo(Checklists.key("Buy seeds")).hasSize(8)
                .isNotEqualTo(Checklists.key("Buy bulbs"));
        assertThat(Checklists.read("- [ ] Buy seeds   ").get(0).key()).isEqualTo(Checklists.key("Buy seeds"));
    }

    @Test
    void aTickCountsWhileItStillNamesItsItem() {
        List<Checklists.Item> items = Checklists.read("- [ ] a\n- [x] b\n- [ ] c");
        assertThat(Checklists.done(items, List.of())).containsExactly(false, true, false);
        assertThat(Checklists.done(items, List.of(tick(0, "a", true), tick(1, "b", false), tick(2, "other", true))))
                .containsExactly(true, false, false);
        assertThat(Checklists.done(items, null)).containsExactly(false, true, false);
    }

    @Test
    void anEditKeepsTheTicksOfTheItemsStillThereWhereverTheyMoved() {
        List<ChecklistTick> ticks = List.of(tick(1, "b", true), tick(2, "c", true));
        List<Checklists.Item> edited = Checklists.read("- [ ] new\n- [ ] a\n- [ ] b\n- [ ] changed c");

        assertThat(Checklists.carry(edited, ticks)).containsExactly(tick(2, "b", true));
        assertThat(Checklists.carry(edited, null)).isEmpty();
    }

    @Test
    void aBackupFileKeepsOnlyWellFormedTicksOnePerPlace() {
        ChecklistTick good = tick(0, "a", true);
        List<ChecklistTick> file = new ArrayList<>(List.of(good, new ChecklistTick(1, "not-hex!", true, AT),
                new ChecklistTick(-1, Checklists.key("b"), true, AT),
                new ChecklistTick(Checklists.MAX_ITEMS, Checklists.key("c"), true, AT),
                tick(0, "d", false), new ChecklistTick(2, null, true, AT)));
        file.add(null);

        assertThat(Checklists.clean(file)).containsExactly(good);
        assertThat(Checklists.clean(null)).isEmpty();
    }

    @Test
    void itemsWithTheSameWordsKeepTheirOwnTicks() {
        List<Checklists.Item> items = Checklists.read("- [ ] test\n- [ ] test\n- [ ] test");
        List<ChecklistTick> ticks = List.of(tick(1, "test", true), tick(2, "test", true));
        assertThat(Checklists.carry(items, ticks)).isEqualTo(ticks);
        assertThat(Checklists.done(items, ticks)).containsExactly(false, true, true);

        List<Checklists.Item> fewer = Checklists.read("- [ ] test\n- [ ] test");
        assertThat(Checklists.carry(fewer, ticks)).as("one moved to the free place, one gone")
                .containsExactly(tick(1, "test", true), tick(0, "test", true));
        assertThat(Checklists.carry(fewer, List.of(tick(0, "test", true), tick(5, "test", false))))
                .as("a moved tick never lands on an item that has one").containsExactly(tick(0, "test", true),
                        tick(1, "test", false));
    }

    @Test
    void theTicksOfItemsPastWhatIsReadOfAVeryLongAnswerAreKept() {
        // re-review: of an answer longer than Batches.MAX_CHARS only its start is read, and the ticks of the items
        // after it were dropped, as if those were gone, whenever it was counted again or another item was ticked
        String answer = "- [ ] first\n" + "x".repeat(com.kvn.promptstore.support.Batches.MAX_CHARS)
                + "\n- [ ] second\n- [x] third\n";
        List<Checklists.Item> items = Checklists.read(answer);
        assertThat(items).extracting(Checklists.Item::text).containsExactly("first");
        List<ChecklistTick> ticks = List.of(tick(0, "first", true), tick(1, "second", true), tick(2, "third", false));

        assertThat(Checklists.readInPart(answer)).isTrue();
        assertThat(Checklists.carry(items, ticks, true)).containsExactlyElementsOf(ticks);
        assertThat(Checklists.set(items, ticks, 0, false, AT, null, true)).as("the first unticked: as written")
                .containsExactly(tick(1, "second", true), tick(2, "third", false));
        // an answer read whole: a tick whose item is gone goes with it, as before
        assertThat(Checklists.readInPart("- [ ] first\n")).isFalse();
        assertThat(Checklists.carry(items, ticks, false)).containsExactly(tick(0, "first", true));
    }
}
