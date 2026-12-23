package com.kvn.promptstore.cloud;

import java.io.IOException;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * Pricing, terms, refunds, delivery, privacy, about and contact, from {@code docs/legal/drafts/cloud-*.md}. The wording
 * needs the owner's approval: nothing is served unless {@code promptstore.legal.published} is true.
 */
@RestController
@Profile("cloud")
class LegalController {

    static final List<String> PAGES = List.of("pricing", "terms", "refunds", "delivery", "privacy", "about", "contact");

    private static final String SHELL = """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8">
              <meta http-equiv="Content-Security-Policy" content="default-src 'self'; object-src 'none'; base-uri 'none'">
              <meta name="viewport" content="width=device-width, initial-scale=1">
              <title>PromptBackup Cloud</title>
              <link rel="stylesheet" href="/cloud.css">
            </head>
            <body>
            <main>
              <nav aria-label="Legal">%s</nav>
              <article id="text">Loading…</article>
            </main>
            <script src="/math.js"></script>
            <script src="/markdown.js"></script>
            <script src="/legal.js"></script>
            </body>
            </html>
            """;

    private final boolean published;

    LegalController(@Value("${promptstore.legal.published:false}") boolean published) {
        this.published = published;
    }

    @GetMapping(value = "/legal/{page:[a-z]+}", produces = "text/html;charset=UTF-8")
    ResponseEntity<String> page(@PathVariable String page) {
        if (!published || !PAGES.contains(page)) {
            return ResponseEntity.notFound().build();
        }
        String links = String.join(" · ", PAGES.stream()
                .map(p -> "<a href=\"/legal/" + p + "\">" + Character.toUpperCase(p.charAt(0)) + p.substring(1) + "</a>")
                .toList());
        return ResponseEntity.ok(SHELL.formatted(links));
    }

    @GetMapping(value = "/legal/{page:[a-z]+}.md", produces = "text/markdown;charset=UTF-8")
    ResponseEntity<byte[]> text(@PathVariable String page) throws IOException {
        if (!published || !PAGES.contains(page)) {
            return ResponseEntity.notFound().build();
        }
        try (var in = new ClassPathResource("legal/cloud-" + page + ".md").getInputStream()) {
            return ResponseEntity.ok(in.readAllBytes());
        }
    }
}
