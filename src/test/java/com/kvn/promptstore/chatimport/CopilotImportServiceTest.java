package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.kvn.promptstore.prompt.BackupResult;
import com.kvn.promptstore.prompt.PromptService;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import tools.jackson.databind.json.JsonMapper;

/**
 * What one session failing does to its part, without a database: the service with a stand-in for {@link
 * PromptService}. Every session here is made up.
 */
class CopilotImportServiceTest {

    private static final long T0 = 1_772_355_600_000L; // 2026-03-01T09:00:00Z
    private final JsonMapper json = JsonMapper.builder().build();
    private final PromptService prompts = mock(PromptService.class);
    private final CopilotImportService service = new CopilotImportService(prompts, json);

    private static String session(String id) {
        return "{\"version\":3,\"sessionId\":\"" + id + "\",\"creationDate\":" + T0 + ",\"requests\":[{\"requestId\":"
                + "\"r1\",\"timestamp\":" + T0 + ",\"message\":{\"text\":\"Why does checkout fail?\"},\"response\":"
                + "[{\"value\":\"A null cart.\"}],\"modelState\":{\"value\":1,\"completedAt\":" + (T0 + 5000) + "}}]}";
    }

    /** A part of windows without a folder, one file per session. */
    private InputStream part(String... ids) {
        List<Map<String, Object>> files = new ArrayList<>();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (String id : ids) {
            byte[] file = session(id).getBytes(StandardCharsets.UTF_8);
            Map<String, Object> entry = new LinkedHashMap<>(); // as the page sends it
            entry.put("folder", null);
            entry.put("name", id + ".json");
            entry.put("size", file.length);
            entry.put("modified", T0 + 86_400_000L);
            entry.put("transferred", false);
            files.add(entry);
            bytes.writeBytes(file);
        }
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.writeBytes((json.writeValueAsString(Map.of("folders", Map.of(), "files", files)) + "\n")
                .getBytes(StandardCharsets.UTF_8));
        body.writeBytes(bytes.toByteArray());
        return new ByteArrayInputStream(body.toByteArray());
    }

    @Test
    void aSessionThatFailsIsCountedAsDamagedAndTheOthersGoOn() throws IOException {
        when(prompts.conversationWorkspace(anyString(), anyString())).thenReturn(Optional.empty());
        when(prompts.conversationWorkspace(anyString(), eq("s-bad"))).thenThrow(new IllegalStateException("made up"));
        when(prompts.backup(any(), anyString())).thenReturn(new BackupResult(7, 1, CopilotImportService.NO_FOLDER,
                false, null));

        CopilotImportResult result = service.importBatch(part("s-bad", "s-good", "s-fine"));

        assertThat(result.sessions()).isEqualTo(3);
        assertThat(result.damaged()).isEqualTo(1);
        assertThat(result.added()).isEqualTo(2);
        assertThat(result.problems()).containsExactly(
                "A chat session couldn't be imported because of an error (the service's log says more)");
    }

    @Test
    void theDatabaseFailingFailsThePart() {
        when(prompts.conversationWorkspace(anyString(), anyString())).thenReturn(Optional.empty());
        when(prompts.backup(any(), anyString())).thenThrow(new DataAccessResourceFailureException("made up"));

        assertThatThrownBy(() -> service.importBatch(part("s-1", "s-2")))
                .isInstanceOf(DataAccessResourceFailureException.class);
    }
}
