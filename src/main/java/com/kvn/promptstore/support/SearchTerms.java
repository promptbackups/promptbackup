package com.kvn.promptstore.support;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The words and "quoted phrases" of a plain search box: at most {@value #MAX_TERMS}, nothing in them is special. */
public final class SearchTerms {

    public static final int MAX_TERMS = 10;
    private static final Pattern TERM = Pattern.compile("\"([^\"]*)\"|(\\S+)");

    private SearchTerms() {
    }

    public static List<String> of(String q) {
        List<String> terms = new ArrayList<>();
        Matcher m = TERM.matcher(q == null ? "" : q);
        while (m.find() && terms.size() < MAX_TERMS) {
            String term = m.group(1) != null ? m.group(1) : m.group(2);
            if (!term.isBlank()) {
                terms.add(term);
            }
        }
        return terms;
    }
}
