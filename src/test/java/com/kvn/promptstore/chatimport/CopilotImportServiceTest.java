package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.kvn.promptstore.prompt.BackupResult;
import com.kvn.promptstore.prompt.PromptInput;
import com.kvn.promptstore.prompt.PromptService;
import com.kvn.promptstore.web.BadRequestException;
import java.util.Arrays;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;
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
        return session(id, "Why does checkout fail?");
    }

    /** A session asking each question a minute after the last. */
    private static String session(String id, String... questions) {
        List<String> requests = new ArrayList<>();
        for (int i = 0; i < questions.length; i++) {
            long at = T0 + i * 60_000L;
            requests.add("{\"requestId\":\"r" + i + "\",\"timestamp\":" + at + ",\"message\":{\"text\":\""
                    + questions[i] + "\"},\"response\":[{\"value\":\"An answer.\"}],\"modelState\":{\"value\":1,"
                    + "\"completedAt\":" + (at + 5000) + "}}");
        }
        return "{\"version\":3,\"sessionId\":\"" + id + "\",\"creationDate\":" + T0 + ",\"requests\":["
                + String.join(",", requests) + "]}";
    }

    /** A part of windows without a folder, one file per session. */
    private InputStream part(String... ids) {
        Map<String, String> sessions = new LinkedHashMap<>();
        for (String id : ids) {
            sessions.put(id, session(id));
        }
        return part(sessions);
    }

    /** A part of windows without a folder: each session id and its file. */
    private InputStream part(Map<String, String> sessions) {
        List<Map<String, Object>> files = new ArrayList<>();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (Map.Entry<String, String> session : sessions.entrySet()) {
            String id = session.getKey();
            byte[] file = session.getValue().getBytes(StandardCharsets.UTF_8);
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
    void aChatTheDatabaseTurnsDownIsSkippedAndTheRestSaved() throws IOException {
        when(prompts.conversationWorkspace(anyString(), anyString())).thenReturn(Optional.empty());
        when(prompts.backup(any(), anyString())).thenAnswer(call -> {
            if (call.getArgument(0, PromptInput.class).prompt().startsWith("Turned down")) {
                throw new DataIntegrityViolationException("made up");
            }
            return new BackupResult(7, 1, CopilotImportService.NO_FOLDER, false, null);
        });

        CopilotImportResult result = service.importBatch(part(Map.of("s-1",
                session("s-1", "Why does checkout fail?", "Turned down by the database", "And the next one?"))));

        assertThat(result.chats()).isEqualTo(3);
        assertThat(result.added()).isEqualTo(2);
        assertThat(result.skipped()).isEqualTo(1);
        assertThat(result.damaged()).isZero();
        assertThat(result.problems()).containsExactly(
                "A chat the database couldn't store was skipped (the service's log says more)");
    }

    @Test
    void anErrorInTheDatabaseQueriesFailsThePartInsteadOfEverySession() {
        when(prompts.conversationWorkspace(anyString(), anyString()))
                .thenThrow(new BadSqlGrammarException("made up", "select", new SQLException("made up", "42601")));

        assertThatThrownBy(() -> service.importBatch(part("s-1", "s-2"))).isInstanceOf(BadSqlGrammarException.class);
    }

    @ParameterizedTest
    @MethodSource("databaseFailures")
    void theDatabaseFailingFailsThePart(RuntimeException failure) {
        when(prompts.conversationWorkspace(anyString(), anyString())).thenReturn(Optional.empty());
        when(prompts.backup(any(), anyString())).thenThrow(failure);

        assertThatThrownBy(() -> service.importBatch(part("s-1", "s-2"))).isSameAs(failure);
    }

    static Stream<RuntimeException> databaseFailures() {
        return Stream.of(new DataAccessResourceFailureException("made up"), new QueryTimeoutException("made up"),
                new CannotCreateTransactionException("made up"), new TransactionSystemException("made up"));
    }

    @Test
    void aChatThatFailsIsSkippedAndTheSessionsOtherChatsGoOn() throws IOException {
        when(prompts.conversationWorkspace(anyString(), anyString())).thenReturn(Optional.empty());
        when(prompts.backup(any(), anyString())).thenAnswer(call -> {
            if (call.getArgument(0, PromptInput.class).prompt().startsWith("Fails")) {
                throw new IllegalStateException("made up");
            }
            return new BackupResult(7, 1, CopilotImportService.NO_FOLDER, false, null);
        });

        CopilotImportResult result = service.importBatch(part(Map.of("s-1",
                session("s-1", "Why does checkout fail?", "Fails for a reason made up", "And the next one?"))));

        // never both added and damaged: the session's chats were saved, one was skipped
        assertThat(result.sessions()).isEqualTo(1);
        assertThat(result.chats()).isEqualTo(3);
        assertThat(result.added()).isEqualTo(2);
        assertThat(result.skipped()).isEqualTo(1);
        assertThat(result.damaged()).isZero();
        assertThat(result.problems()).containsExactly(
                "A chat couldn't be imported because of an error (the service's log says more)");
    }

    @Test
    void aRefusedPartIsTakenToItsEndSoThePageHearsWhyAndGoesOn() throws IOException {
        // the server closes the connection on an upload it leaves unread, and the page takes that for a service gone
        String manifest = "{\"files\":[{\"name\":\"big.json\",\"size\":" + (CopilotImportService.MOST_BYTES + 1) + "}]}\n";
        byte[] body = Arrays.copyOf(manifest.getBytes(StandardCharsets.UTF_8), 3 * 1024 * 1024);
        ByteArrayInputStream in = new ByteArrayInputStream(body);

        assertThatThrownBy(() -> service.importBatch(in)).isInstanceOf(BadRequestException.class);

        assertThat(in.available()).isZero();
    }
}
