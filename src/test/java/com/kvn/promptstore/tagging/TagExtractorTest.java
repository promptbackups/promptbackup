package com.kvn.promptstore.tagging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class TagExtractorTest {

    private final TagExtractor extractor = new TagExtractor();

    @Test
    void picksTheTechnologiesAndTopicOfAChat() {
        List<String> tags = extractor.extract(
                "How do I retry a failed Kafka message without blocking the rest of the partition?",
                """
                Send it to a retry topic and let a delayed consumer try again. With Spring Boot and Spring Kafka:

                ```java
                @RetryableTopic(attempts = "4", backoff = @Backoff(delay = 1000))
                @KafkaListener(topics = "orders")
                void onOrder(Order order) { payments.charge(order); }
                ```
                The retries go to orders-retry-0 and so on; Spring Boot wires the topics for you.""", 4);
        assertThat(tags).containsExactlyInAnyOrder("kafka", "retry", "spring-boot");
    }

    @Test
    void theLongestSpellingWinsAndAllSpellingsMeetInOneTag() {
        assertThat(extractor.extract("Spring Boot or springboot or spring-boot?", "", 4)).containsExactly("spring-boot");
        assertThat(extractor.extract("Node.js vs NodeJS", "", 4)).containsExactly("node-js");
        assertThat(extractor.extract("Is C# faster than C++?", "", 4)).containsExactly("c-sharp", "cpp");
        assertThat(extractor.extract("postgres or PostgreSQL, both with psql", "", 4)).containsExactly("postgres");
    }

    @Test
    void everydayWordsOnlyMatchWhenWrittenAsTheProductName() {
        assertThat(extractor.extract("How should I react when we go to the spring fair?", "", 4)).isEmpty();
        assertThat(extractor.extract("React hooks or Spring for this?", "", 4)).containsExactly("react", "spring");
        assertThat(extractor.extract("Write it in Rust or golang", "", 4)).containsExactly("rust", "go");
    }

    @Test
    void picturesStoredHereAreNotWords() {
        String sha = "0123456789abcdef".repeat(4);
        String twoPictures = "![IMG_7897.JPG](/api/attachments/" + sha + "/IMG_7897.png)\n![IMG_7898.JPG]("
                + "/api/attachments/" + sha.replace('0', '1') + "/IMG_7898.png)\nWhich Kafka topics are these?";
        assertThat(extractor.extract(twoPictures, "Two kites. ![kite](/api/attachments/" + sha + ") ![kite]("
                + "</api/attachments/" + sha + "/k.webp> \"Kite\")", 4)).doesNotContain("img", "attachments", "jpg", "png",
                "api", "kite.webp").contains("kafka");
    }

    @Test
    void whatAnImportLeftOutIsNoTopicButAFileNameStillIs() {
        String prompt = "[image not imported]\n\n[image not imported]\n\nWhat do these screenshots show? "
                + "[file not imported]\n[file not imported: kafka-consumer-lag.pdf]";
        String response = "[image not imported]\n\nWithout the pictures I can only guess.";
        List<String> tags = extractor.extract(prompt, response, 4);
        assertThat(tags).doesNotContain("imported").contains("kafka");
        assertThat(extractor.extract("[image not imported] [image not imported] [file not imported]", "", 4))
                .isEmpty();
    }

    @Test
    void runsOfSpacesAroundAPictureAddressCostLittle() {
        String at = "/api/attachments/" + "ab".repeat(32);
        String spaces = " ".repeat(1000);
        for (String unit : List.of("![a](" + at + spaces + "x", "![a](" + at + "/k.png" + spaces + "x",
                "![a](" + spaces + at + spaces + "x", "![a](" + spaces + "<" + spaces + at + spaces + ">" + spaces + "x",
                "![a](" + at + "\t".repeat(1000) + "'t" + spaces + "x")) {
            String text = unit.repeat(TagExtractor.MAX_CHARS / unit.length() + 1);
            long start = System.nanoTime();
            assertThat(extractor.extract(text, text, 4)).doesNotContain("attachments", "api");
            assertThat(java.time.Duration.ofNanos(System.nanoTime() - start)).as(unit.substring(0, 12))
                    .isLessThan(java.time.Duration.ofMillis(500));
        }
    }

    @Test
    void aLongLineAfterAnImageMarkIsReadWithoutTrouble() throws InterruptedException {
        String sha = "0123456789abcdef".repeat(4);
        String picture = "![kite](/api/attachments/" + sha + "/kite.png)";
        String noBreak = "![" + "a".repeat(100_000) + "/api/attachments/" + sha;
        List<List<String>> found = new ArrayList<>();
        Throwable[] failed = new Throwable[1];
        // on a thread with a small stack, as a request or a background job may have
        Thread thread = new Thread(null, () -> {
            try {
                // "![" and a line that never closes it: the words are read, the picture left out
                found.add(extractor.extract(picture + "\n\n![" + "Kafka lag ".repeat(10_000), "", 4));
                found.add(extractor.extract(noBreak, noBreak, 4));
            } catch (Throwable e) {
                failed[0] = e;
            }
        }, "small-stack", 256 * 1024);
        thread.start();
        thread.join();
        assertThat(failed[0]).isNull();
        assertThat(found.get(0)).contains("kafka");
        assertThat(found.get(1)).doesNotContain("attachments", "api");
    }

    @Test
    void theAnswerAloneMustMentionATagTwice() {
        assertThat(extractor.extract("How do I cache this lookup?", "You could use Redis.", 4))
                .containsExactly("caching");
        assertThat(extractor.extract("How do I cache this lookup?", "Use Redis. Redis keeps it in memory.", 4))
                .containsExactly("caching", "redis");
    }

    @Test
    void thePromptWeighsMoreThanTheAnswer() {
        List<String> tags = extractor.extract("Docker question", "kubernetes kubernetes kubernetes", 4);
        assertThat(tags).containsExactly("docker", "kubernetes");
    }

    @Test
    void outsideTheDictionaryRecurringWordsOfThePromptBecomeTags() {
        List<String> tags = extractor.extract(
                "What does the heart line mean in palmistry? Is palmistry reliable?",
                "In palmistry the heart line runs below the fingers. Palmistry readers link it to feelings.", 4);
        assertThat(tags).startsWith("palmistry").doesNotContain("what", "does", "the", "mean", "is");
    }

    @Test
    void theAnswerCountsForAKeywordWrittenBothAsSingularAndPluralInThePrompt() {
        // "invoice"/"invoices" merge into one keyword; the answer's "invoices" must count for it too
        List<String> tags = extractor.extract("budget budget, invoice or invoices?",
                "Invoices first: invoices, invoices and invoices again.", 1);
        assertThat(tags).containsExactly("invoice");
    }

    @Test
    void keywordsAreNeitherEverydayWordsNorNumbers() {
        assertThat(extractor.extract("Please help, please help, 2026 2026 2026, thanks thanks", "", 4)).isEmpty();
    }

    @Test
    void keywordsOnlyFillUpWhenTheDictionaryFoundLittle() {
        List<String> tags = extractor.extract("Kafka, Redis and Postgres for invoices, invoices, invoices", "", 4);
        assertThat(tags).containsExactly("kafka", "redis", "postgres");
    }

    @Test
    void respectsTheLimitAndEmptyInput() {
        assertThat(extractor.extract("Java, Kotlin, Scala, Groovy and Python", "", 2)).hasSize(2);
        assertThat(extractor.extract(null, null, 4)).isEmpty();
        assertThat(extractor.extract("Java", "", 0)).isEmpty();
    }

    @Test
    void aBadDictionaryLineFailsLoudly() {
        assertThatThrownBy(() -> new TagExtractor("no colon here", ""))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("no colon here");
        assertThatThrownBy(() -> new TagExtractor("x: one two three four", ""))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("1-3 words");
    }
}
