package com.kvn.promptstore.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import com.kvn.promptstore.prompt.PromptService;

/**
 * How a pinned conversation is listed to AI tools: its uri names its first chat and its name's first words, as a uri
 * may hold them (Claude Code shows the uri when you type @, and finds it by those words).
 */
class PinnedConversationsTest {

    @Test
    void theUriHoldsTheNamesWordsInPlainLowerCaseLettersAndDigits() {
        assertThat(PinnedConversations.slug("Cache expiry design")).isEqualTo("cache-expiry-design");
        assertThat(PinnedConversations.slug("Café au lait: über-schnell, v2!"))
                .isEqualTo("cafe-au-lait-uber-schnell-v2");
        assertThat(PinnedConversations.slug("  -- Why? --  ")).isEqualTo("why");
        assertThat(PinnedConversations.slug("Как настроить кэш")).as("no such letters: the id alone").isEmpty();
    }

    @Test
    void aLongNameIsCutAfterAWholeWord() {
        String name = "Why does the Kafka consumer of the orders topic retry forever after a rebalance in production";
        String slug = PinnedConversations.slug(name);
        assertThat(slug).isEqualTo("why-does-the-kafka-consumer-of-the-orders-topic-retry");
        assertThat(slug.length()).isLessThanOrEqualTo(PinnedConversations.SLUG_MOST);
        assertThat(PinnedConversations.slug("x".repeat(70))).as("one long word: cut where it must")
                .hasSize(PinnedConversations.SLUG_MOST);
    }

    @Test
    void aResourceWithoutWordsForItsUriIsNamedByItsFirstChatAlone() {
        McpSchema.Resource resource = PinnedConversations.resource(
                new PromptService.Pinned(42, "Как настроить кэш", 3, "research"));
        assertThat(resource.uri()).isEqualTo("promptbackup://conversations/42");
        assertThat(resource.name()).isEqualTo("Как настроить кэш");
        assertThat(resource.description()).isEqualTo("Pinned in PromptBackup: 3 questions in the workspace research");
    }
}
