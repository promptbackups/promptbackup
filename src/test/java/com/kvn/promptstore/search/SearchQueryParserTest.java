package com.kvn.promptstore.search;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SearchQueryParserTest {

    @Test
    void plainTextPassesThrough() {
        ParsedQuery q = SearchQueryParser.parse("kafka retry");
        assertThat(q.ftsText()).isEqualTo("kafka retry");
        assertThat(q.mustContain()).isEmpty();
        assertThat(q.mustNotContain()).isEmpty();
    }

    @Test
    void caretWordBecomesLiteral() {
        ParsedQuery q = SearchQueryParser.parse("kafka ^@Transactional");
        assertThat(q.ftsText()).isEqualTo("kafka");
        assertThat(q.mustContain()).containsExactly("@Transactional");
    }

    @Test
    void quotedCaretLiteral() {
        ParsedQuery q = SearchQueryParser.parse("^\"dead letter\" queue");
        assertThat(q.mustContain()).containsExactly("dead letter");
        assertThat(q.ftsText()).isEqualTo("queue");
    }

    @Test
    void unterminatedQuotedCaretLiteralRunsToEnd() {
        assertThat(SearchQueryParser.parse("^\"dead letter").mustContain()).containsExactly("dead letter");
    }

    @Test
    void negatedCaretLiteral() {
        ParsedQuery q = SearchQueryParser.parse("kafka -^@Deprecated");
        assertThat(q.mustNotContain()).containsExactly("@Deprecated");
        assertThat(q.mustContain()).isEmpty();
        assertThat(q.ftsText()).isEqualTo("kafka");
    }

    @Test
    void keepsWebsearchOperators() {
        assertThat(SearchQueryParser.parse("\"dead letter\" -spring OR x").ftsText())
                .isEqualTo("\"dead letter\" -spring OR x");
    }

    @Test
    void screenshotExample() {
        ParsedQuery q = SearchQueryParser.parse("kafka retry \"dead letter\" -spring ^@Transactional");
        assertThat(q.ftsText()).isEqualTo("kafka retry \"dead letter\" -spring");
        assertThat(q.mustContain()).containsExactly("@Transactional");
    }

    @Test
    void blankGivesEmpty() {
        for (String raw : new String[] {null, "", "   "}) {
            ParsedQuery q = SearchQueryParser.parse(raw);
            assertThat(q.ftsText()).isEmpty();
            assertThat(q.mustContain()).isEmpty();
            assertThat(q.mustNotContain()).isEmpty();
            assertThat(q.isEmpty()).isTrue();
        }
    }

    @Test
    void loneCaretIgnored() {
        ParsedQuery q = SearchQueryParser.parse("kafka ^ retry -^");
        assertThat(q.ftsText()).isEqualTo("kafka retry");
        assertThat(q.mustContain()).isEmpty();
        assertThat(q.mustNotContain()).isEmpty();
    }
}
