package com.kvn.promptstore.code;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The code library: the code blocks of the saved answers, newest first; one block in full. */
@RestController
@RequestMapping("/api/code")
class CodeController {

    private final CodeService code;

    CodeController(CodeService code) {
        this.code = code;
    }

    @GetMapping
    CodePage search(@RequestParam(required = false) String q, @RequestParam(required = false) String language,
            @RequestParam(required = false) Long workspaceId, @RequestParam(required = false) Boolean starred,
            @RequestParam(required = false) String from, @RequestParam(required = false) String to,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return code.search(CodeQuery.of(q, language, workspaceId, starred, from, to, page, size));
    }

    @GetMapping("/{id}")
    CodeBlock get(@PathVariable long id) {
        return code.get(id);
    }
}
