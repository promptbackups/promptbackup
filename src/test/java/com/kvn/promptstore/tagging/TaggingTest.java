package com.kvn.promptstore.tagging;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class TaggingTest {

    private final Tagging tagging = new Tagging();
    private static final String PROMPT = "How do I retry a failed Kafka message in Spring Boot with Redis as a cache?";

    @Test
    void chosenTagsComeFirstAndStayAsGiven() {
        Tagging.Tags tags = tagging.forNew(List.of(" Kafka ", "orders"), PROMPT, "");
        assertThat(tags.all()).startsWith("kafka", "orders");
        assertThat(tags.auto()).isNotEmpty().doesNotContain("kafka", "orders");
        assertThat(tags.all()).hasSize(2 + tags.auto().size()).doesNotHaveDuplicates();
    }

    @Test
    void addsAtMostFourAndStopsAtSixInTotal() {
        assertThat(tagging.forNew(List.of(), PROMPT, "").auto()).hasSizeLessThanOrEqualTo(Tagging.MAX_AUTO);
        Tagging.Tags five = tagging.forNew(List.of("a", "b", "c", "d", "e"), PROMPT, "");
        assertThat(five.all()).hasSize(Tagging.MAX_TOTAL);
        assertThat(five.auto()).hasSize(1);
        Tagging.Tags six = tagging.forNew(List.of("a", "b", "c", "d", "e", "f"), PROMPT, "");
        assertThat(six.auto()).isEmpty();
        assertThat(six.all()).containsExactly("a", "b", "c", "d", "e", "f");
    }

    @Test
    void noTextMeansOnlyTheChosenTags() {
        assertThat(tagging.forNew(List.of("x"), "", null)).isEqualTo(new Tagging.Tags(List.of("x"), List.of()));
        assertThat(tagging.forNew(null, null, null)).isEqualTo(new Tagging.Tags(List.of(), List.of()));
    }

    @Test
    void redoKeepsTheChosenTagsAndReplacesTheAutomaticOnes() {
        Tagging.Tags first = tagging.forNew(List.of("mine"), "Kafka retry", "");
        assertThat(first.auto()).contains("kafka");

        Tagging.Tags again = tagging.redo(first.all(), first.auto(), "Docker compose for Postgres", "");
        assertThat(again.all()).startsWith("mine").contains("docker", "postgres").doesNotContain("kafka");
        assertThat(again.auto()).doesNotContain("mine");
    }

    @Test
    void anEditThatSendsTheSameTagsBackLeavesTheChoiceAsItWas() {
        Tagging.Tags first = tagging.forNew(List.of("mine"), "Kafka retry", "");
        Tagging.State saved = new Tagging.State(first.all(), first.auto(), first.version());

        // an edit form sends every tag back, automatic ones included: still automatic, redone for the new text
        Tagging.Tags edited = tagging.forEdit(first.all(), saved, "Docker compose for Postgres", "");
        assertThat(edited.version()).isEqualTo(Tagging.VERSION);
        assertThat(edited.all()).startsWith("mine").contains("docker", "postgres").doesNotContain("kafka");

        // a real change of the tags makes them the person's own
        Tagging.Tags changed = tagging.forEdit(List.of("mine", "kafka", "extra"), saved, "Docker", "");
        assertThat(changed).isEqualTo(new Tagging.Tags(List.of("mine", "kafka", "extra"), List.of(), Tagging.CHOSEN));

        // hand-set tags stay hand-set, whether the edit leaves them out or sends them back
        Tagging.State chosen = new Tagging.State(List.of("mine"), List.of(), Tagging.CHOSEN);
        assertThat(tagging.forEdit(null, chosen, "Docker", "")).isEqualTo(changedTo(List.of("mine")));
        assertThat(tagging.forEdit(List.of("Mine"), chosen, "Docker", "")).isEqualTo(changedTo(List.of("mine")));
    }

    private static Tagging.Tags changedTo(List<String> tags) {
        return new Tagging.Tags(tags, List.of(), Tagging.CHOSEN);
    }

    @Test
    void aFailingExtractorNeverCostsTheSave() {
        Tagging broken = new Tagging((primary, secondary, max) -> {
            throw new IllegalStateException("dictionary bug");
        });
        assertThat(broken.forNew(List.of("Kafka"), PROMPT, "answer")).isEqualTo(new Tagging.Tags(List.of("kafka"), List.of()));
    }

    @Test
    void anExtractorThatRunsOutOfStackNeverCostsTheSave() {
        Tagging broken = new Tagging((primary, secondary, max) -> {
            throw new StackOverflowError();
        });
        assertThat(broken.forNew(List.of("Kafka"), PROMPT, "answer")).isEqualTo(new Tagging.Tags(List.of("kafka"), List.of()));
    }

    /**
     * The backfill and an edit redo the automatic tags; an extractor that fails says nothing about them, so the item
     * keeps every tag it had (the backfill then marks it done, as its own catch would).
     */
    @Test
    void aFailingExtractorLeavesARedoneItemItsAutomaticTags() {
        for (Tagging broken : List.of(new Tagging((primary, secondary, max) -> {
            throw new IllegalStateException("dictionary bug");
        }), new Tagging((primary, secondary, max) -> {
            throw new StackOverflowError();
        }))) {
            Tagging.Tags redone = broken.redo(List.of("mine", "kafka", "spring"), List.of("kafka", "spring"), PROMPT,
                    "answer");
            assertThat(redone).isEqualTo(new Tagging.Tags(List.of("mine", "kafka", "spring"), List.of("kafka", "spring")));

            Tagging.State saved = new Tagging.State(List.of("mine", "kafka"), List.of("kafka"), Tagging.VERSION);
            assertThat(broken.forEdit(null, saved, "Docker", "")).isEqualTo(new Tagging.Tags(List.of("mine", "kafka"),
                    List.of("kafka")));
        }
    }

    @Test
    void chosenTagsAreTheOnesNotAddedAutomatically() {
        assertThat(new Tagging.State(List.of("a", "kafka"), List.of("kafka"), Tagging.VERSION).chosen()).containsExactly("a");
        assertThat(new Tagging.State(List.of("a", "b"), List.of(), (short) 0).chosen()).containsExactly("a", "b");
    }

    @Test
    void redoOfAnUntaggedItemTreatsItsTagsAsChosen() {
        Tagging.Tags tags = tagging.redo(List.of("kafka"), List.of(), "Kafka with Redis", "");
        assertThat(tags.all()).startsWith("kafka").contains("redis");
        assertThat(tags.auto()).containsExactly("redis");
    }
}
