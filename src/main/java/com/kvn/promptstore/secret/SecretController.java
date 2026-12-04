package com.kvn.promptstore.secret;

import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The "Keys and passwords" check: {@code GET /api/secrets} lists what was found (never the values),
 * {@code GET /api/secrets/summary} counts it, {@code POST /api/secrets/redact} blanks out the chosen ones and
 * {@code POST /api/secrets/{id}/ignore} marks one "not a secret" in every chat
 * ({@code DELETE} undoes that).
 */
@RestController
@RequestMapping("/api/secrets")
class SecretController {

    private final SecretService secrets;
    private final SecretRedactor redactor;

    SecretController(SecretService secrets, SecretRedactor redactor) {
        this.secrets = secrets;
        this.redactor = redactor;
    }

    record RedactRequest(List<Long> ids) {
    }

    @GetMapping
    SecretList list(@RequestParam(required = false) Long workspaceId) {
        return secrets.list(workspaceId);
    }

    @GetMapping("/summary")
    SecretList.Summary summary() {
        return secrets.summary();
    }

    @PostMapping("/redact")
    SecretList.Redacted redact(@RequestBody RedactRequest request) {
        return redactor.redact(request == null ? null : request.ids());
    }

    @PostMapping("/{id}/ignore")
    Map<String, Integer> ignore(@PathVariable long id) {
        return Map.of("removed", secrets.ignore(id));
    }

    @DeleteMapping("/{id}/ignore")
    Map<String, Integer> unignore(@PathVariable long id) {
        return Map.of("restored", secrets.unignore(id));
    }
}
