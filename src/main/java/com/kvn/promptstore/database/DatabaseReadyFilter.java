package com.kvn.promptstore.database;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * Until the database has been reached and migrated, the REST API and both MCP transports answer 503 "Database
 * unavailable" (RFC 9457) instead of failing deep inside a query. The UI and actuator stay available.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
class DatabaseReadyFilter extends OncePerRequestFilter {

    private final DatabaseStatus status;
    private final JsonMapper json = JsonMapper.builder().build();

    DatabaseReadyFilter(DatabaseStatus status) {
        this.status = status;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return status.ready() || !(path.startsWith("/api/") || path.equals("/mcp") || path.startsWith("/mcp/")
                || path.equals("/sse"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, status.describe());
        problem.setTitle("Database unavailable");
        response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
        response.setHeader("Retry-After", String.valueOf(status.retryInterval().toSeconds()));
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(json.writeValueAsString(problem));
    }
}
