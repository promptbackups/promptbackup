package com.kvn.promptstore.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kvn.promptstore.ApiTestSupport;
import java.io.IOException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

/** Every error the page or an AI tool can run into answers with a sentence a person can act on. */
class ErrorMessagesApiTest extends ApiTestSupport {

    private MvcTestResult postRaw(String uri, MediaType type, String body) {
        var request = mvc.post().uri(uri).contentType(type);
        return (body == null ? request : request.content(body)).exchange();
    }

    private static void says(MvcTestResult result, int status, String... parts) {
        assertThat(result).hasStatus(status);
        String detail = read(result, "$.detail");
        for (String part : parts) {
            assertThat(detail).contains(part);
        }
        assertThat(detail).doesNotContain("Failed to", "Exception", "tools.jackson", "java.");
    }

    @Test
    void numbersInTheAddressThatAreNotNumbers() {
        says(get("/api/prompts/abc"), 400, "\"id\" must be a whole number", "(got \"abc\")");
        says(get("/api/prompts/99999999999999999999"), 400, "\"id\" is out of range");
        says(get("/api/prompts/search?size=ten"), 400, "\"size\" must be a whole number");
    }

    @Test
    void bodiesThatAreNotTheExpectedJson() {
        says(postRaw("/api/prompts", MediaType.APPLICATION_JSON, "{\"prompt\": "), 400, "not valid JSON", "line 1");
        says(postRaw("/api/prompts", MediaType.APPLICATION_JSON, null), 400, "has no content");
        says(postRaw("/api/prompts", MediaType.APPLICATION_JSON, "{\"prompt\":\"p\",\"tags\":\"kafka\"}"), 400,
                "\"tags\" has the wrong type: it must be a list");
        says(postRaw("/api/prompts", MediaType.APPLICATION_JSON, "{\"prompt\":\"p\",\"workspaceId\":\"x\"}"), 400,
                "\"workspaceId\" has the wrong type: it must be a whole number");
        says(postRaw("/api/prompts", MediaType.APPLICATION_JSON, "{\"prompt\":\"p\",\"workspaceId\":99999999999999999999}"),
                400, "\"workspaceId\" is out of range");
        says(postRaw("/api/prompts/bulk", MediaType.APPLICATION_JSON,
                "{\"items\":[{\"prompt\":\"p\"},{\"prompt\":\"q\",\"tags\":\"x\"}]}"), 400,
                "\"items[1].tags\" has the wrong type: it must be a list");
        says(postRaw("/api/prompts", MediaType.TEXT_PLAIN, "hello"), 415, "Send this as application/json",
                "it was sent as text/plain");
    }

    @Test
    void addressesAndMethodsThatDoNotExist() {
        says(get("/api/nope"), 404, "There is nothing at /api/nope");
        says(mvc.patch().uri("/api/prompts/1").exchange(), 405, "PATCH is not supported for /api/prompts/1", "use ");
    }

    @Test
    void searchesThatCanNeverMatch() {
        says(get("/api/prompts/search?from=2026-05-01&to=2026-01-01"), 400, "start date (from) is after the end date (to)");
        says(get("/api/prompts/search?q=" + "a".repeat(2001)), 400, "too long (2001 characters)", "at most 2000");
        assertThat(get("/api/prompts/search?q=" + "a".repeat(2000))).hasStatusOk();
        says(get("/api/prompts/search?q=x&mode=magic"), 400, "Unknown search mode \"magic\"");
    }

    @Test
    void itemsThatDoNotExist() {
        says(get("/api/prompts/987654"), 404, "Prompt #987654 doesn't exist");
        says(get("/api/notes/987654"), 404, "Note #987654 doesn't exist");
        says(putJson("/api/notebooks/987654", Map.of("name", "x")), 404, "Notebook #987654 doesn't exist");
        says(mvc.delete().uri("/api/workspaces/987654").exchange(), 404, "Workspace #987654 doesn't exist");
    }

    @Test
    void emptyOrForeignFilesToImport() {
        says(postRaw("/api/backup/import", MediaType.parseMediaType("application/gzip"), null), 400, "The file is empty");
        // refused from its first bytes, before any of it is written (security review LOW)
        says(postRaw("/api/backup/import", MediaType.APPLICATION_JSON, "not json at all"), 400,
                "not a PromptBackup export", "neither a .json.gz nor a .json file", "Choose a .json.gz or .json file");
        says(postRaw("/api/backup/import", MediaType.APPLICATION_JSON, "{\"format\": nope}"), 400,
                "not a PromptBackup export", "not valid JSON", "Choose a .json.gz or .json file");
        says(postRaw("/api/backup/import", MediaType.parseMediaType("application/gzip"),
                "\u001f\u008b not really gzip"), 400, "not a PromptBackup export");
    }

    @Test
    void emptyInputSaysWhatIsMissing() {
        says(postJson("/api/prompts", Map.of("prompt", "  ")), 400, "The prompt text is empty");
        says(postJson("/api/prompts/bulk", Map.of("items", java.util.List.of())), 400, "Nothing to import");
        says(postJson("/api/notes", Map.of("workspace", "w", "title", "t")), 400, "The note is empty");
        says(postJson("/api/notebooks", Map.of("name", "n")), 400, "Say which workspace");
        says(postJson("/api/workspaces", Map.of("name", "")), 400, "The workspace needs a name");
    }

    @Test
    void anUnexpectedFailureSaysSoWithoutInternals() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/prompts/1");
        ProblemDetail problem = new ApiExceptionHandler().unexpected(new IllegalStateException("NPE in row mapper"), request);
        assertThat(problem.getStatus()).isEqualTo(500);
        assertThat(problem.getDetail()).isEqualTo(ApiExceptionHandler.UNEXPECTED).doesNotContain("NPE");
    }

    @Test
    void aDatabaseThatWentAwayAfterStartupIsReportedAsUnavailable() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/prompts");
        var noConnection = new org.springframework.transaction.CannotCreateTransactionException(
                "Could not open JDBC Connection for transaction", new java.net.ConnectException("Connection refused"));
        ProblemDetail problem = new ApiExceptionHandler().transaction(noConnection);
        assertThat(problem.getStatus()).isEqualTo(503);
        assertThat(problem.getDetail()).isEqualTo(ErrorText.DATABASE_DOWN);
        assertThat(new ApiExceptionHandler().unexpected(new IllegalStateException("wrapped", noConnection), request)
                .getStatus()).isEqualTo(503);
    }

    @Test
    void theDatabaseRunningOutOfMemoryIsSaidAsSuchNeverAsUnreachable() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/backup/import");
        // as PostgreSQL says it (SQLSTATE 53200, here its lock table full) and Spring translates it (class 53: a
        // resource failure); it said "not reachable or busy", which was not so
        var server = new java.sql.SQLException("ERROR: out of shared memory\n  Hint: You might need to increase "
                + "\"max_locks_per_transaction\".", "53200");
        var translated = new org.springframework.dao.DataAccessResourceFailureException("PreparedStatementCallback",
                server);
        ApiExceptionHandler handler = new ApiExceptionHandler();
        for (ProblemDetail problem : java.util.List.of(handler.database(translated),
                handler.transaction(new org.springframework.transaction.TransactionSystemException("commit failed",
                        server)),
                handler.unexpected(new IllegalStateException("wrapped", translated), request))) {
            assertThat(problem.getStatus()).isEqualTo(503);
            assertThat(problem.getTitle()).isEqualTo("Database out of memory");
            assertThat(problem.getDetail()).isEqualTo(ErrorText.DATABASE_OUT_OF_MEMORY);
        }
        assertThat(ErrorText.databaseUnreachable(translated)).isFalse();
        assertThat(ErrorText.DATABASE_OUT_OF_MEMORY).isEqualTo("PromptBackup's database ran out of memory, so this "
                + "could not be done. Try again in a moment; if it keeps happening, the app's log has the details.");
    }

    @Test
    void runningOutOfMemoryIsSaidAsSuchNeverAsTheDatabase() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/backup/run");
        // as the PostgreSQL driver reports it while reading results (SQLState 53200), which Spring translates as a
        // resource failure; and as Spring passes on an error thrown by a controller
        var driver = new java.sql.SQLException("Ran out of memory retrieving query results.", "53200",
                new OutOfMemoryError("Java heap space"));
        var translated = new org.springframework.dao.DataAccessResourceFailureException("PreparedStatementCallback",
                driver);
        ApiExceptionHandler handler = new ApiExceptionHandler();
        for (ProblemDetail problem : java.util.List.of(handler.database(translated),
                handler.unexpected(new IllegalStateException("wrapped", translated), request),
                handler.unexpected(new jakarta.servlet.ServletException("Handler dispatch failed",
                        new OutOfMemoryError("Java heap space")), request))) {
            assertThat(problem.getStatus()).isEqualTo(503);
            assertThat(problem.getTitle()).isEqualTo("Out of memory");
            assertThat(problem.getDetail()).isEqualTo(ErrorText.OUT_OF_MEMORY);
        }
        assertThat(ErrorText.databaseUnreachable(translated)).isFalse();
        // code review nit 11: true wherever it is read. An installed PromptBackup ends when memory runs out
        // (-XX:+ExitOnOutOfMemoryError) and answers nothing; one that answers this is still running
        assertThat(ErrorText.OUT_OF_MEMORY).isEqualTo("PromptBackup ran out of memory, so this could not be finished. "
                + "Try again; if it keeps happening, the app's log has the details.");
    }

    @Test
    void anAnswerAlreadyOnItsWayIsNeverTurnedIntoAnErrorTheServerBreaksItOff() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/backup/export");
        MockHttpServletResponse started = new MockHttpServletResponse();
        started.getOutputStream().write(new byte[] {0x1f, (byte) 0x8b});
        started.flushBuffer(); // part of a download sent (PBACKUP-30 review, MAJOR 1)
        ApiExceptionHandler handler = new ApiExceptionHandler();
        var database = new org.springframework.jdbc.BadSqlGrammarException("PreparedStatementCallback",
                "select ... from prompt_template", new java.sql.SQLException("relation does not exist", "42P01"));
        var unexpected = new IllegalStateException("a bug");
        var transaction = new org.springframework.transaction.CannotCreateTransactionException("no connection");
        assertThatThrownBy(() -> handler.database(database, started)).isSameAs(database);
        assertThatThrownBy(() -> handler.transaction(transaction, started)).isSameAs(transaction);
        assertThatThrownBy(() -> handler.unexpected(unexpected, request, started)).isSameAs(unexpected);

        MockHttpServletResponse notStarted = new MockHttpServletResponse();
        assertThat(handler.database(database, notStarted).getStatus()).isEqualTo(500);
        assertThat(handler.transaction(transaction, notStarted).getStatus()).isEqualTo(503);
        assertThat(handler.unexpected(unexpected, request, notStarted).getStatus()).isEqualTo(500);
        assertThat(handler.unexpected(new IOException("Broken pipe"), request, started))
                .as("a client gone is still nothing to answer").isNull();
    }

    @Test
    void aClosedConnectionIsNotAnError() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/backup/export");
        assertThat(new ApiExceptionHandler().unexpected(new AsyncRequestNotUsableException("gone"), request)).isNull();
        assertThat(new ApiExceptionHandler().unexpected(new IOException("Broken pipe"), request)).isNull();
    }
}
