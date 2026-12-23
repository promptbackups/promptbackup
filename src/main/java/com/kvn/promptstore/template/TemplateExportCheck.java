package com.kvn.promptstore.template;

import java.util.List;

/**
 * What to warn of before prompts leave in a file: those holding something like a key or password (their kinds, never
 * the value), and those with a cell a spreadsheet would take for a formula.
 */
public record TemplateExportCheck(List<Secret> secrets, List<String> formulas) {

    public record Secret(String name, List<String> kinds) {
    }
}
