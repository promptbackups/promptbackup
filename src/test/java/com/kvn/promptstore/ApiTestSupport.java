package com.kvn.promptstore;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * Full-stack test base: real app on a random port (MockMvc for REST, real HTTP for MCP) + disposable Postgres;
 * tables are emptied before every test. All subclasses share one application context and one container.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"promptstore.backup.dir=target/test-backups",
        "promptstore.tagging.backfill=false", "promptstore.code.backfill=false", "promptstore.secrets.backfill=false",
        "promptstore.checklist.backfill=false", "promptstore.ai-reads.purge-initial-delay-ms=86400000",
        "promptstore.pins.mcp-sync-ms=86400000", "promptstore.backup.copies.retry-ms=86400000"})
        // tests call tagUntagged(), indexPending(), countPending(), AiReadService.prune() and PinnedResources.sync()
        // themselves; a timed job's query (prompt_entry, then workspace) could deadlock with cleanDatabase's TRUNCATE
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
public abstract class ApiTestSupport {

    @Autowired
    protected MockMvcTester mvc;

    @Autowired
    protected JdbcClient jdbc;

    @Autowired
    protected JsonMapper json;

    @Autowired
    private org.springframework.context.ApplicationContext context;

    protected <T> T getBean(Class<T> type) {
        return context.getBean(type);
    }

    @BeforeEach
    void cleanDatabase() {
        jdbc.sql("TRUNCATE workspace, attachment, prompt_template, secret_ignored, secret_blanked, suggestion, ai_read,"
                + " backup_copies, backup_copy_file RESTART IDENTITY CASCADE").update();
    }

    protected MvcTestResult postJson(String uri, Object body) {
        return mvc.post().uri(uri).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)).exchange();
    }

    protected MvcTestResult putJson(String uri, Object body) {
        return mvc.put().uri(uri).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)).exchange();
    }

    protected MvcTestResult get(String uri, Object... vars) {
        return mvc.get().uri(uri, vars).exchange();
    }

    protected static <T> T read(MvcTestResult result, String path) {
        try {
            return JsonPath.read(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8), path);
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A JSON value for an assertion that needs no type, such as {@code isNull()}. */
    protected static Object value(MvcTestResult result, String path) {
        return read(result, path);
    }

    /** A JSON array; its element type comes from where it goes, so callers need no unchecked cast. */
    protected static <E> List<E> list(MvcTestResult result, String path) {
        return read(result, path);
    }

    protected static long readLong(MvcTestResult result, String path) {
        return ((Number) read(result, path)).longValue();
    }
}
