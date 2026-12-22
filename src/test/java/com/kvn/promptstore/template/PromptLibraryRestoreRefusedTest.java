package com.kvn.promptstore.template;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * A library prompt that passes every check and that the database refuses all the same (nothing known does today: this
 * stands in for what no check foresaw) is left out in its own savepoint: the restore's transaction is not spoiled, and
 * the chats and the other prompts after it are restored.
 */
class PromptLibraryRestoreRefusedTest extends ApiTestSupport {

    @MockitoSpyBean
    TemplateRepository repository;

    @AfterEach
    void forget() {
        reset(repository);
    }

    @Test
    void aPromptTheDatabaseRefusesIsLeftOutAndTheRestIsRestored() {
        doAnswer(call -> {
            // a statement the database refuses, in the restore's own transaction, as a refused insert would be
            return jdbc.sql("select ?::text").param("a\u0000b").query(String.class).single();
        }).when(repository).insert(eq("Refused"), anyString(), anyString(), any());
        String file = """
                {"format":"promptbackup-export","version":2,"workspaces":[{"id":1,"name":"alpha"}],
                 "templates":[{"id":1,"name":"Refused","body":"Body"},{"id":2,"name":"After it","body":"Body"}],
                 "prompts":[{"id":1,"workspaceId":1,"prompt":"Kafka retry?","response":"Use a DLT."}]}""";

        MvcTestResult result = mvc.post().uri("/api/backup/import").contentType(MediaType.APPLICATION_JSON)
                .content(file).exchange();

        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.templatesInvalid")).isEqualTo(1);
        assertThat(readLong(result, "$.templatesImported")).isEqualTo(1);
        assertThat(readLong(result, "$.promptsImported")).isEqualTo(1);
        assertThat(list(get("/api/templates"), "$[*].name")).containsExactly("After it");
    }
}
