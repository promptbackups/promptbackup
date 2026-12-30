package com.kvn.promptstore.cloud;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

/**
 * The pages Razorpay asks a business to publish (pricing, terms, privacy, cancellation and refunds, shipping, contact)
 * and about, from {@code docs/legal/cloud}. Only wording the owner approved is there.
 */
@RestController
@Profile("cloud")
class LegalController {

    static final List<String> PAGES = List.of("pricing", "terms", "privacy", "refunds", "shipping", "contact", "about");

    private static final String SHELL = """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8">
              <meta http-equiv="Content-Security-Policy" content="default-src 'self'; object-src 'none'; base-uri 'none'">
              <meta name="viewport" content="width=device-width, initial-scale=1">
              <title>%s · PromptBackup Cloud</title>
              <link rel="stylesheet" href="/cloud.css">
            </head>
            <body>
            <main>
              <nav aria-label="Legal">%s · <a href="/">PromptBackup Cloud</a> ·
                <a href="https://promptbackups.com">PromptBackup website</a></nav>
              <article id="text">Loading…</article>
              <noscript><pre class="plain">%s</pre></noscript>
            </main>
            <script src="/math.js"></script>
            <script src="/markdown.js"></script>
            <script src="/legal.js"></script>
            </body>
            </html>
            """;

    @GetMapping(value = "/legal/{page:[a-z]+}", produces = "text/html;charset=UTF-8")
    ResponseEntity<String> page(@PathVariable String page) throws IOException {
        if (!PAGES.contains(page)) {
            return ResponseEntity.notFound().build();
        }
        String links = String.join(" · ", PAGES.stream()
                .map(p -> "<a href=\"/legal/" + p + "\">" + Character.toUpperCase(p.charAt(0)) + p.substring(1) + "</a>")
                .toList());
        String text = new String(read(page), StandardCharsets.UTF_8);
        String title = text.lines().findFirst().orElse("").replaceFirst("^# ", "");
        // the text is in the page itself too, for readers and checkers that run no script
        return ResponseEntity.ok(SHELL.formatted(HtmlUtils.htmlEscape(title, "UTF-8"), links,
                HtmlUtils.htmlEscape(text, "UTF-8")));
    }

    @GetMapping(value = "/legal/{page:[a-z]+}.md", produces = "text/markdown;charset=UTF-8")
    ResponseEntity<byte[]> text(@PathVariable String page) throws IOException {
        if (!PAGES.contains(page)) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(read(page));
    }

    private static byte[] read(String page) throws IOException {
        try (var in = new ClassPathResource("legal/" + page + ".md").getInputStream()) {
            return in.readAllBytes();
        }
    }
}
