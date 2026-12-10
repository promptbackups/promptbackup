package com.kvn.promptstore.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import com.kvn.promptstore.note.NoteService;
import com.kvn.promptstore.prompt.PromptService;

/**
 * How a pinned conversation or note is listed to AI tools: its uri names it and its name's first words, as a uri may
 * hold them (Claude Code shows the uri when you type @, and finds it by those words).
 */
class PinnedResourcesTest {

    @Test
    void theUriHoldsTheNamesWordsInPlainLowerCaseLettersAndDigits() {
        assertThat(PinnedResources.slug("Cache expiry design")).isEqualTo("cache-expiry-design");
        assertThat(PinnedResources.slug("Café au lait: über-schnell, v2!"))
                .isEqualTo("cafe-au-lait-uber-schnell-v2");
        assertThat(PinnedResources.slug("  -- Why? --  ")).isEqualTo("why");
        assertThat(PinnedResources.slug("Как настроить кэш")).as("no such letters: the id alone").isEmpty();
    }

    @Test
    void aLongNameIsCutAfterAWholeWord() {
        String name = "Why does the Kafka consumer of the orders topic retry forever after a rebalance in production";
        String slug = PinnedResources.slug(name);
        assertThat(slug).isEqualTo("why-does-the-kafka-consumer-of-the-orders-topic-retry");
        assertThat(slug.length()).isLessThanOrEqualTo(PinnedResources.SLUG_MOST);
        assertThat(PinnedResources.slug("x".repeat(70))).as("one long word: cut where it must")
                .hasSize(PinnedResources.SLUG_MOST);
    }

    @Test
    void aResourceWithoutWordsForItsUriIsNamedByItsFirstChatAlone() {
        McpSchema.Resource resource = PinnedResources.resource(
                new PromptService.Pinned(42, "Как настроить кэш", 3, "research"));
        assertThat(resource.uri()).isEqualTo("promptbackup://conversations/42");
        assertThat(resource.name()).isEqualTo("Как настроить кэш");
        assertThat(resource.description()).isEqualTo("Pinned in PromptBackup: 3 questions in the workspace research");
    }

    @Test
    void aPinnedNoteIsNamedByItsTitleAndSaysWhereItIsKept() {
        McpSchema.Resource resource = PinnedResources.resource(
                new NoteService.PinnedNote(7, "How I like answers: short, with code first", "About me", "personal"));
        assertThat(resource.uri()).isEqualTo("promptbackup://notes/7/how-i-like-answers-short-with-code-first");
        assertThat(resource.name()).isEqualTo("How I like answers: short, with code first");
        assertThat(resource.title()).isEqualTo(resource.name());
        assertThat(resource.description())
                .isEqualTo("Pinned in PromptBackup: a note in the notebook About me of the workspace personal");
        assertThat(resource.mimeType()).isEqualTo("application/json");
        assertThat(PinnedResources.resource(new NoteService.PinnedNote(8, "Кэш", "General", "research")).uri())
                .isEqualTo("promptbackup://notes/8");
    }

    @Test
    void aLongNoteTitleIsCutForItsNameLikeAConversations() {
        String title = "A note with a long title that goes on and on about the cache, its expiry and its size limits";
        assertThat(NoteService.pinnedName(title, 9)).hasSize(PromptService.PINNED_NAME).endsWith("…");
        assertThat(NoteService.pinnedName("  Project brief  ", 9)).isEqualTo("Project brief");
        assertThat(NoteService.pinnedName(" ", 9)).isEqualTo("Note 9");
    }
}
