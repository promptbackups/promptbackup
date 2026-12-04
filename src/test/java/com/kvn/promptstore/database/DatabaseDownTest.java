package com.kvn.promptstore.database;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * The service may start before the network or the k8s database is up: the app must still start, answer the UI and
 * report "Database unavailable" instead of crashing. Points at a closed local port — never at the cluster.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:postgresql://127.0.0.1:1/none",
        "spring.datasource.hikari.connection-timeout=250",
        "promptstore.db.retry-seconds=3600"})
@AutoConfigureMockMvc
class DatabaseDownTest {

    @Autowired
    MockMvcTester mvc;

    private static String body(MvcTestResult result) throws Exception {
        return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    @Test
    void apiAnswers503WithAProblemDetail() throws Exception {
        MvcTestResult result = mvc.get().uri("/api/workspaces").exchange();
        assertThat(result).hasStatus(503);
        assertThat((String) JsonPath.read(body(result), "$.title")).isEqualTo("Database unavailable");
        assertThat((String) JsonPath.read(body(result), "$.detail")).contains("retrying");
    }

    @Test
    void mcpAnswers503() {
        assertThat(mvc.post().uri("/mcp").contentType(MediaType.APPLICATION_JSON)
                .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}").exchange()).hasStatus(503);
    }

    @Test
    void healthIsDownButTheUiStillLoads() {
        assertThat(mvc.get().uri("/actuator/health").exchange()).hasStatus(503);
        assertThat(mvc.get().uri("/index.html").exchange()).hasStatusOk();
    }
}
