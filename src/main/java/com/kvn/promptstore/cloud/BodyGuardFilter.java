package com.kvn.promptstore.cloud;

import com.kvn.promptstore.secret.SaveRules;
import com.kvn.promptstore.web.BadRequestException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * What every request body goes through in the cloud: a size limit counted on the bytes really read, the account's
 * storage limit, and the key check on every text in it, so no way of writing can be forgotten.
 */
class BodyGuardFilter extends OncePerRequestFilter {

    private static final int SIGN_IN_MAX = 16 * 1024;
    private static final int BODY_MAX = 4 * 1024 * 1024;
    private static final Set<String> WRITES = Set.of("POST", "PUT", "PATCH");

    private final SaveRules rules;
    private final JsonMapper json = JsonMapper.builder().build();

    BodyGuardFilter(SaveRules rules) {
        this.rules = rules;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!WRITES.contains(request.getMethod())) {
            chain.doFilter(request, response);
            return;
        }
        String path = request.getServletPath() + (request.getPathInfo() == null ? "" : request.getPathInfo());
        // signed by its sender as sent: never rewritten. The webhook limits the size itself.
        if (path.equals(BillingController.WEBHOOK)) {
            chain.doFilter(request, response);
            return;
        }
        // with no account bound (signing in, the account page, a page, the website's question) nothing of anyone's
        // is written: a small body, no room to check and nothing to rewrite
        boolean unbound = Tenant.current().isEmpty();
        int max = unbound ? SIGN_IN_MAX : BODY_MAX;
        byte[] body = request.getContentLengthLong() > max ? null : request.getInputStream().readNBytes(max + 1);
        if (body == null || body.length > max) {
            refuse(response, "That is too large: at most " + max / 1024 + " KB.");
            return;
        }
        if (unbound) {
            chain.doFilter(replaced(request, body), response); // sign-in tokens are left as they are, too
            return;
        }
        // /mcp saves through the services, which check for room themselves; reading through it must go on working
        // nor may the ways to make room be shut
        boolean frees = path.endsWith("/bulk-delete") || path.endsWith("/dismiss") || path.equals("/api/trash/restore");
        if (!frees && !path.equals("/mcp")) {
            try {
                rules.requireRoom(body.length);
            } catch (BadRequestException e) {
                refuse(response, e.getMessage());
                return;
            }
        }
        chain.doFilter(replaced(request, path.startsWith("/api/attachments") ? body : cleaned(body)), response);
    }

    private byte[] cleaned(byte[] body) {
        try {
            JsonNode tree = json.readTree(body);
            return tree.isMissingNode() ? body : json.writeValueAsBytes(cleaned(tree));
        } catch (JacksonException e) {
            return body; // not JSON: the endpoint refuses it itself
        }
    }

    private JsonNode cleaned(JsonNode node) {
        if (node.isString()) {
            return json.getNodeFactory().stringNode(rules.clean(node.stringValue()));
        }
        if (node instanceof ObjectNode object) {
            object.propertyNames().stream().toList().forEach(name -> object.set(name, cleaned(object.get(name))));
        } else if (node instanceof ArrayNode array) {
            for (int i = 0; i < array.size(); i++) {
                array.set(i, cleaned(array.get(i)));
            }
        }
        return node;
    }

    private void refuse(HttpServletResponse response, String why) throws IOException {
        response.setStatus(413);
        response.setContentType("application/problem+json");
        response.getOutputStream().write(json.writeValueAsBytes(java.util.Map.of("detail", why)));
    }

    private static HttpServletRequest replaced(HttpServletRequest request, byte[] body) {
        return new HttpServletRequestWrapper(request) {
            @Override
            public ServletInputStream getInputStream() {
                ByteArrayInputStream in = new ByteArrayInputStream(body);
                return new ServletInputStream() {
                    @Override
                    public int read() {
                        return in.read();
                    }

                    @Override
                    public int read(byte[] buffer, int offset, int length) {
                        return in.read(buffer, offset, length);
                    }

                    @Override
                    public boolean isFinished() {
                        return in.available() == 0;
                    }

                    @Override
                    public boolean isReady() {
                        return true;
                    }

                    @Override
                    public void setReadListener(ReadListener listener) {
                        throw new UnsupportedOperationException();
                    }
                };
            }

            @Override
            public BufferedReader getReader() {
                return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
            }

            @Override
            public int getContentLength() {
                return body.length;
            }

            @Override
            public long getContentLengthLong() {
                return body.length;
            }
        };
    }
}
