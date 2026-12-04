package com.kvn.promptstore.template;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import com.kvn.promptstore.template.Placeholders.Field;

/**
 * {{field}} placeholders: the parts of a reused prompt that change each time. app.js has the same rules
 * (templateFields, fillTemplate; scripts/test-markdown.js runs these cases too).
 */
class PlaceholdersTest {

    @Test
    void fieldsComeInTheOrderTheyAreFirstUsed() {
        assertThat(Placeholders.fields("Review {{file}} for {{ Risk Level }} issues, then fix {{file}}."))
                .containsExactly(new Field("file", "file"), new Field("risk_level", "Risk Level"));
    }

    @Test
    void spellingsOfOneNameAreOneField() {
        assertThat(Placeholders.fields("{{Target language}}, {{target-language}} and {{TARGET_LANGUAGE}}"))
                .containsExactly(new Field("target_language", "Target language"));
    }

    @Test
    void namesInAnyAlphabetWork() {
        assertThat(Placeholders.fields("Traduis {{язык}} et {{日本語}} ({{1st item}}) {{भाषा चुनें}}"))
                .containsExactly(new Field("язык", "язык"), new Field("日本語", "日本語"),
                        new Field("1st_item", "1st item"), new Field("भाषा_चुनें", "भाषा चुनें"));
    }

    @Test
    void codeThatUsesBracesIsNotAField() {
        String code = "run: echo ${{ secrets.TOKEN }} ${{ matrix }}\n<p>{{{raw}}}</p> {{user.name}} {{ }} {{-}} "
                + "{{\nname\n}} {{" + "x".repeat(41) + "}} {{a|upper}}";
        assertThat(Placeholders.fields(code)).isEmpty();
        assertThat(Placeholders.fields(null)).isEmpty();
    }

    @Test
    void aFortyCharacterNameIsStillAField() {
        assertThat(Placeholders.fields("{{" + "x".repeat(40) + "}}")).hasSize(1);
    }

    @Test
    void fillingReplacesEverySpellingOfAField() {
        String body = "Translate {{Text}} into {{ target language }}. Keep {{text}} short.";
        assertThat(Placeholders.fill(body, Map.of("text", "Hola", "target_language", "English")))
                .isEqualTo("Translate Hola into English. Keep Hola short.");
    }

    @Test
    void anEmptyFieldKeepsItsPlaceholder() {
        assertThat(Placeholders.fill("A {{x}} B {{ y }} C", Map.of("x", ""))).isEqualTo("A {{x}} B {{ y }} C");
    }

    @Test
    void valuesGoInExactlyAsTyped() {
        assertThat(Placeholders.fill("{{a}} / {{b}}", Map.of("a", "{{b}}", "b", "$1 \\n $")))
                .isEqualTo("{{b}} / $1 \\n $");
    }

    @Test
    void textAroundTheFieldsStaysByteForByte() {
        assertThat(Placeholders.fill("a\r\n{{x}}  \r\n\t${{ y }}", Map.of("x", "1", "y", "2")))
                .isEqualTo("a\r\n1  \r\n\t${{ y }}");
    }
}
