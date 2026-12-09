package com.kvn.promptstore.prompt;

import static com.kvn.promptstore.prompt.ChapterConversations.API;
import static com.kvn.promptstore.prompt.ChapterConversations.PHYSICS;
import static com.kvn.promptstore.prompt.ChapterConversations.TRIP;
import static com.kvn.promptstore.prompt.ChapterConversations.topicStarts;
import static com.kvn.promptstore.prompt.ChapterConversations.turns;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import com.kvn.promptstore.prompt.ChapterConversations.Chat;

/**
 * Where a conversation turns to a new topic, worked out from its words alone: the questions on each side of a gap
 * are compared, a chapter starts where they share the least, and each chapter is named after the word it uses most
 * that the rest of the conversation hardly uses.
 */
class ChapterSplitTest {

    private static List<Integer> positions(List<ChapterSplit.Chapter> chapters) {
        return chapters.stream().map(ChapterSplit.Chapter::position).toList();
    }

    private static List<String> names(List<ChapterSplit.Chapter> chapters) {
        return chapters.stream().map(ChapterSplit.Chapter::name).toList();
    }

    @Test
    void aProjectSplitsWhereEachOfItsTopicsStartsNamedAfterIt() {
        List<ChapterSplit.Chapter> chapters = ChapterSplit.split(turns(API));

        assertThat(topicStarts(API)).containsExactly(1, 5, 9, 13);
        assertThat(positions(chapters)).isEqualTo(topicStarts(API));
        assertThat(names(chapters)).containsExactly("Docker", "Tables", "Endpoints", "Kubernetes");
    }

    @Test
    void aChapterStartsOnlyWhereATopicDoes() {
        // the food and the budget share tickets, cash and yen: that change is left to its user
        List<ChapterSplit.Chapter> chapters = ChapterSplit.split(turns(TRIP));

        assertThat(positions(chapters)).containsExactly(1, 4, 8);
        assertThat(topicStarts(TRIP)).containsAll(positions(chapters));
        assertThat(names(chapters)).containsExactly("Flight", "Kyoto", "Ticket");
    }

    @Test
    void aConversationThatKeepsToOneTopicGetsNoChapters() {
        assertThat(ChapterSplit.split(turns(PHYSICS))).isEmpty();
    }

    @Test
    void aChapterHasAtLeastThreeQuestions() {
        List<Chat> three = new ArrayList<>(API.subList(0, 3));
        three.addAll(API.subList(12, 15));
        assertThat(positions(ChapterSplit.split(turns(three)))).containsExactly(1, 4);

        List<Chat> two = new ArrayList<>(API.subList(0, 2));
        two.addAll(API.subList(12, 16));
        assertThat(ChapterSplit.split(turns(two))).as("two questions make no chapter").isEmpty();
        assertThat(ChapterSplit.split(turns(API.subList(0, 5)))).isEmpty();
        assertThat(ChapterSplit.MIN_QUESTIONS).isEqualTo(6);
    }

    @Test
    void aQuestionOffTheTopicStartsNoChapterOfItsOwn() {
        List<Chat> detour = new ArrayList<>(API.subList(0, 6));
        detour.add(new Chat("cat", "What is a good name for a grey cat?",
                "Short names work best for cats: Smokey, Ash, Pebble or Misty suit a grey cat. Cats learn names with "
                        + "one or two syllables and a clear vowel, so call the cat by name when you feed it."));
        detour.addAll(API.subList(6, 16));

        List<ChapterSplit.Chapter> chapters = ChapterSplit.split(turns(detour));
        assertThat(positions(chapters)).containsExactly(1, 5, 10, 14);
        assertThat(names(chapters)).containsExactly("Docker", "Tables", "Endpoints", "Kubernetes");
    }

    @Test
    void aWordIsReadWithoutTheApostrophesItEndsWithAndPluralsAsOne() {
        assertThat(ChapterSplit.bare("users'")).isEqualTo("users");
        assertThat(ChapterSplit.bare("Kafka's")).isEqualTo("Kafka");
        assertThat(ChapterSplit.bare("Kafka’s")).isEqualTo("Kafka");
        assertThat(ChapterSplit.bare("KAFKA'S")).isEqualTo("KAFKA");
        assertThat(ChapterSplit.bare("rock'n'roll")).isEqualTo("rock'n'roll");
        assertThat(ChapterSplit.bare("Docker")).isEqualTo("Docker");
        assertThat(ChapterSplit.bare("it's")).isEqualTo("it");

        assertThat(ChapterSplit.singular("queries")).isEqualTo("query");
        assertThat(ChapterSplit.singular("classes")).isEqualTo("class");
        assertThat(ChapterSplit.singular("offsets")).isEqualTo("offset");
        assertThat(ChapterSplit.singular("status")).isEqualTo("status");
        assertThat(ChapterSplit.singular("analysis")).isEqualTo("analysis");
        assertThat(ChapterSplit.singular("class")).isEqualTo("class");
        assertThat(ChapterSplit.singular("gas")).isEqualTo("gas");
        assertThat(ChapterSplit.singular("ties")).isEqualTo("tie");
    }

    @Test
    void aChapterStartsAtTheBottomOfADeepDipFarEnoughFromEitherEnd() {
        // how much the questions on each side of each gap share: after question 1, 2, 3, ...
        assertThat(ChapterSplit.gaps(new double[] {.8, .8, .8, .1, .8, .8, .8, .8, .8})).containsExactly(4);
        assertThat(ChapterSplit.gaps(new double[] {.8, .1, .8, .8, .8, .8, .8, .8, .8})).as("near the start").isEmpty();
        assertThat(ChapterSplit.gaps(new double[] {.8, .8, .8, .8, .8, .8, .8, .1, .8})).as("near the end").isEmpty();
        assertThat(ChapterSplit.gaps(new double[] {.8, .8, .8, .1, .3, .5, .8, .8, .8})).as("never on the slope")
                .containsExactly(4);
        assertThat(ChapterSplit.gaps(new double[] {.8, .8, .8, .1, .2, .3, .4, .5, .6, .7, .8, .8}))
                .as("nor on a long slope, far from the bottom").containsExactly(4);
        assertThat(ChapterSplit.gaps(new double[] {.5, .5, .5, .5, .5, .5, .5, .5, .5})).as("flat").isEmpty();
    }

    @Test
    void aShallowDipAmongDeepOnesStartsNoneAndOfTwoCloseDipsTheDeeperStarts() {
        assertThat(ChapterSplit.gaps(new double[] {.8, .8, .8, .1, .8, .8, .8, .75, .8, .8, .8, .1, .8, .8, .8}))
                .containsExactly(4, 12);
        assertThat(ChapterSplit.gaps(new double[] {.8, .8, .8, .2, .8, .1, .8, .8, .8, .8, .8})).containsExactly(6);
    }

    /** Questions given straight as their weighed words: a, b and c each a chapter's own, x and y shared. */
    @SafeVarargs
    private static List<Map<String, Double>> words(List<Map<String, Double>>... chapters) {
        List<Map<String, Double>> all = new ArrayList<>();
        for (List<Map<String, Double>> chapter : chapters) {
            all.addAll(chapter);
        }
        return all;
    }

    @Test
    void chaptersStayOnlyWhereTheyStandApartTheWorstPairMergedFirst() {
        var own = List.of(Map.of("x", 1.0), Map.of("x", 1.0), Map.of("x", 1.0));
        var other = List.of(Map.of("y", 1.0), Map.of("y", 1.0), Map.of("y", 1.0));
        assertThat(ChapterSplit.keepApart(words(own, other), List.of(1, 4))).as("apart").containsExactly(1, 4);

        // each question a word of its own besides a shared one: the two halves hang together no better than they
        // hang together with each other
        var a = List.of(Map.of("x", .5, "a1", 1.0), Map.of("x", .5, "a2", 1.0), Map.of("x", .5, "a3", 1.0));
        var b = List.of(Map.of("x", .5, "b1", 1.0), Map.of("x", .5, "b2", 1.0), Map.of("x", .5, "b3", 1.0));
        assertThat(ChapterSplit.keepApart(words(a, b), List.of(1, 4))).as("one topic").isEmpty();

        // questions that share no word with each other make no chapter
        var lone = List.of(Map.of("a1", 1.0), Map.of("a2", 1.0), Map.of("a3", 1.0));
        var alone = List.of(Map.of("b1", 1.0), Map.of("b2", 1.0), Map.of("b3", 1.0));
        assertThat(ChapterSplit.keepApart(words(lone, alone), List.of(1, 4))).isEmpty();

        // the pair sharing most merges first, after which the other pair stands apart
        var c = List.of(Map.of("y", 1.5, "c1", 1.0), Map.of("y", 1.5, "c2", 1.0), Map.of("y", 1.5, "c3", 1.0));
        var bridge = List.of(Map.of("x", 1.0, "y", 1.0, "b1", 1.0), Map.of("x", 1.0, "y", 1.0, "b2", 1.0),
                Map.of("x", 1.0, "y", 1.0, "b3", 1.0));
        var start = List.of(Map.of("x", 1.0, "a1", 1.0), Map.of("x", 1.0, "a2", 1.0), Map.of("x", 1.0, "a3", 1.0));
        assertThat(ChapterSplit.keepApart(words(c, bridge, start), List.of(1, 4, 7))).containsExactly(1, 4);
    }

    @Test
    void aChatsWordsAreCountedAWordAtMostTenTimesAndOnlyAsFarAsRead() {
        Map<String, Integer> count = new java.util.LinkedHashMap<>();
        Map<String, Map<String, Integer>> forms = new java.util.LinkedHashMap<>();
        ChapterSplit.read("Kafka " + "kafka ".repeat(20) + "go db k8s and brokers’ Broker", 1_000, 3, count, forms);
        assertThat(count).as("ten times at most, three times each in a question").containsEntry("kafka", 30);
        assertThat(count).containsEntry("k8s", 3).containsEntry("broker", 6).doesNotContainKeys("go", "db", "and");
        assertThat(forms.get("kafka")).containsEntry("Kafka", 3).containsEntry("kafka", 60);
        assertThat(forms.get("broker")).containsOnlyKeys("brokers", "Broker");

        Map<String, Integer> cut = new java.util.LinkedHashMap<>();
        ChapterSplit.read("alpha beta gamma", 10, 1, cut, new java.util.LinkedHashMap<>());
        assertThat(cut).containsOnlyKeys("alpha", "beta");
        assertThat(ChapterSplit.bare("brokers’")).isEqualTo("brokers");
    }

    @Test
    void aChapterIsNamedAfterAWordTwoOfItsQuestionsUseElseByItsQuestions() {
        List<Map<String, Integer>> counts = List.of(Map.of("alpha", 3), Map.of("beta", 3), Map.of("gamma", 3));
        List<Map<String, Map<String, Integer>>> written = List.of(Map.of("alpha", Map.of("Alpha", 3)),
                Map.of("beta", Map.of("beta", 3)), Map.of("gamma", Map.of("gamma", 3)));
        Map<String, Integer> total = Map.of("alpha", 4, "beta", 3, "gamma", 3);
        assertThat(ChapterSplit.name(counts, written, total, 1, 3)).isEqualTo("Questions 1 to 3");

        List<Map<String, Integer>> shared = List.of(Map.of("alpha", 3), Map.of("alpha", 1, "beta", 3),
                Map.of("gamma", 3));
        List<Map<String, Map<String, Integer>>> forms = List.of(Map.of("alpha", Map.of("Alpha", 3)),
                Map.of("alpha", Map.of("alpha", 1), "beta", Map.of("beta", 3)), Map.of("gamma", Map.of("gamma", 3)));
        assertThat(ChapterSplit.name(shared, forms, total, 1, 3)).as("as written most").isEqualTo("Alpha");
    }

    @Test
    void chatsWithoutWordsAreReadWithoutTrouble() {
        List<ChapterSplit.Turn> empty = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            empty.add(new ChapterSplit.Turn(i % 2 == 0 ? null : " ", i % 3 == 0 ? "" : "!!! 42 ..."));
        }
        assertThat(ChapterSplit.split(empty)).isEmpty();
        assertThat(ChapterSplit.split(List.of())).isEmpty();
    }
}
