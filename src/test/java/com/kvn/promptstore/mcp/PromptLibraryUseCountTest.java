package com.kvn.promptstore.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import com.kvn.promptstore.ApiTestSupport;
import com.kvn.promptstore.template.PromptTemplate;
import com.kvn.promptstore.template.TemplateService;

/**
 * Counting the uses of a slash command when something goes wrong: a count that fails never fails the command, and a
 * command that fails is not counted.
 */
class PromptLibraryUseCountTest extends ApiTestSupport {

    @LocalServerPort
    int port;

    @MockitoSpyBean
    TemplateService templates;

    McpSyncClient client;

    @BeforeEach
    void connect() {
        var transport = HttpClientStreamableHttpTransport.builder("http://localhost:" + port).endpoint("/mcp").build();
        client = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(30)).build();
        client.initialize();
    }

    @AfterEach
    void disconnect() {
        client.close();
        reset(templates);
    }

    private long create(String name, String body) {
        return readLong(postJson("/api/templates", Map.of("name", name, "body", body)), "$.id");
    }

    private McpSchema.GetPromptResult run(String command, Map<String, Object> arguments) {
        return client.getPrompt(McpSchema.GetPromptRequest.builder(command).arguments(arguments).build());
    }

    @Test
    void aSlashCommandWhoseUseCantBeCountedStillGivesItsText() {
        long id = create("Explain", "Explain {{topic}} simply.");
        doThrow(new DataAccessResourceFailureException("the database is busy")).when(templates).used(anyLong());

        McpSchema.GetPromptResult filled = run("explain", Map.of("topic", "Kafka"));

        assertThat(((McpSchema.TextContent) filled.messages().getFirst().content()).text())
                .isEqualTo("Explain Kafka simply.");
        verify(templates).used(id);
        assertThat(readLong(get("/api/templates/{id}", id), "$.useCount")).isZero();
    }

    @Test
    void aSlashCommandThatFailsIsNotCounted() {
        long id = create("Explain", "Explain {{topic}} simply.");
        PromptTemplate found = templates.get(id);
        // found, then its text can't be filled in: the AI tool gets an error and no use is counted
        doReturn(Optional.of(new PromptTemplate(found.id(), found.name(), found.command(), null, found.fields(),
                found.createdAt(), found.updatedAt(), found.description(), found.tags(), found.starredAt(),
                found.useCount(), found.lastUsedAt()))).when(templates).findByCommand(eq("explain"));

        assertThatThrownBy(() -> run("explain", Map.of("topic", "Kafka"))).isNotNull();

        verify(templates, never()).used(anyLong());
        assertThat(readLong(get("/api/templates/{id}", id), "$.useCount")).isZero();
    }
}
