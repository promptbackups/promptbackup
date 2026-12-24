package com.kvn.promptstore.secret;

import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.support.Text;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** The values here are made up, and written in parts so that no scanner takes this file for a leak. */
class BlankedMaskTest {

    private static final String VALUE = "Kj7#pQ2v" + "Xm9a";
    private static final String NOTE = "[secret removed]";

    private static BlankedMask mask(String... values) {
        List<BlankedMask.Kept> kept = new ArrayList<>();
        for (String value : values) {
            kept.add(new BlankedMask.Kept(Text.sha256(value), value.length()));
        }
        return new BlankedMask(kept);
    }

    @Test
    void aValueIsFoundWhereAWordBeginsAndEnds() {
        BlankedMask mask = mask(VALUE);

        for (String around : List.of("%s", "say %s again", "\"%s\"", "(%s).", "pw=%s&x=1", "`%s`", "a_%s_b", "é%sé",
                "😀%s😀", "line\\n%s\\n", "mysql -p%s db", "%s,%s", "是%s的")) {
            String text = around.replace("%s", VALUE);
            assertThat(mask.mask(text)).as(around).isEqualTo(around.replace("%s", NOTE));
        }
    }

    @Test
    void aValueInsideALongerWordOrInOtherCapitalsStays() {
        BlankedMask mask = mask(VALUE);

        for (String text : List.of("x" + VALUE, VALUE + "1", VALUE.toLowerCase(), VALUE.substring(1),
                VALUE.substring(0, 11), "nothing of it here")) {
            assertThat(mask.mask(text)).isEqualTo(text);
        }
    }

    @Test
    void valuesThatOverlapAreMaskedAsOne() {
        assertThat(mask("alpha beta-1", "beta-1 gamma").mask("say alpha beta-1 gamma now"))
                .isEqualTo("say " + NOTE + " now");
    }

    @Test
    void onlyAPrivateKeyGoesOverLines() {
        String key = "-----BEGIN " + "PRIVATE KEY-----\n" + "QUJDREVGR0hJSktMTU5PUFFSU1RVVldYWVo=\n" + "-----END "
                + "PRIVATE KEY-----";

        assertThat(mask(key).mask("the key:\n" + key + "\nthe end")).isEqualTo("the key:\n" + NOTE + "\nthe end");
        assertThat(mask("first\nsecond").mask("first\nsecond")).isEqualTo("first\nsecond");
    }

    @Test
    void whatIsKeptOfAValue() {
        assertThat(BlankedMask.forms("short1!")).isEmpty();
        assertThat(BlankedMask.forms("Ab3$x9")).isEmpty();
        assertThat(BlankedMask.forms("  Abc!23456  ")).containsExactly("Abc!23456");
        assertThat(BlankedMask.forms("Abc!23456;")).containsExactly("Abc!23456;", "Abc!23456");
        // as a title holds it, without *, _ and backticks
        assertThat(BlankedMask.forms("my_Pass*word`9")).containsExactly("my_Pass*word`9", "myPassword9");
        assertThat(BlankedMask.forms("a_b_c_1_2")).containsExactly("a_b_c_1_2"); // without them, too short
        assertThat(BlankedMask.forms("pa*ss*wo*rd")).containsExactly("pa*ss*wo*rd"); // without them, a word
        // the bracket a sentence or a line of code put after it: "&password=…) now"
        assertThat(BlankedMask.forms("Abc!23456)")).containsExactly("Abc!23456)", "Abc!23456");
        assertThat(BlankedMask.forms("Abc!23456)]}>.,;:")).containsExactly("Abc!23456)]}>.,;:", "Abc!23456)]}>",
                "Abc!23456");
    }

    /** What the blank-out question says of a value's other copies: masked only when the value itself is kept. */
    @Test
    void whetherAValueItselfIsKept() {
        for (String value : List.of(VALUE, " " + VALUE + " ", VALUE + ");", "my_Pass*word`9", "password123")) {
            assertThat(BlankedMask.keeps(value)).as(value).isTrue();
        }
        for (String value : List.of("short1!", "postgres", "(postgres)".substring(1), "input1.value",
                "Ab3$x9z)")) { // the last: kept with its bracket, but the seven characters before it are not
            assertThat(BlankedMask.keeps(value)).as(value).isFalse();
        }
    }

    /** Masking one of these would take it out of every chat that merely says it, and nothing takes a value back. */
    @Test
    void anOrdinaryWordOrANameInCodeIsNotKept() {
        for (String word : List.of("postgres", "Postgres!".replace("!", ""), "getUserPasswordFromStore",
                "correct-horse-battery", "new-password", "GOOGLE_CLIENT_SECRET", "__init_password__", "pässwörter",
                "e.target.value", "process.env.API_TOKEN", "input1.value", "response.data.v2.access", "row.pw_hash2",
                "api_key_v2", "DB_PASSWORD_2", "etc/app/secret", "my_pass_12", "john.smith2024")) {
            assertThat(BlankedMask.forms(word)).as(word).isEmpty();
            for (String after : List.of(";", ",", ".", ":", ")", "]", "}", ">", ");")) {
                assertThat(BlankedMask.forms(word + after)).as(word + after).isEmpty();
            }
        }
    }

    @Test
    void whateverElseIsEightCharactersOrMoreIsKept() {
        for (String value : List.of("Summer-2024", "Admin_123", "welcome1", "password123", "admin_123", VALUE,
                "Passw0rd.secure", "Summer.2024", "Summer2024.Winter", "correct horse battery", "Welcome!",
                "ghp" + "_Ab3dEf6hIj9kLm2nOp5qRs8tUv1wXy4zBc7d")) {
            assertThat(BlankedMask.forms(value)).as(value).contains(value);
        }
    }

    @Test
    void charactersOfEveryWidthAreCounted() {
        String value = "pässwörd-密码€😀-7";

        assertThat(mask(value).mask("é😀 € " + value + " \uD800 " + value))
                .isEqualTo("é😀 € " + NOTE + " \uD800 " + NOTE);
    }

    @Test
    void aMaskedValueDoesNotHideTheRestOfALongerOne() {
        String key = "sk-" + "proj-" + "Ab3dEf6hIj9kLm2nOp5qRs8tUv1wXy4zBc7d";
        String text = "password=Zz9-" + VALUE + " and " + key;

        assertThat(Secrets.redact(text, Secrets.found(text), mask(VALUE, "proj-Ab3dEf6hIj9").in(text)))
                .isEqualTo("password=[password removed] and [OpenAI API key removed]");
    }

    @Test
    void whereNothingBlankedOutStandsTheTextIsBlankedAsBefore() {
        String text = "DB_PASSWORD=" + VALUE + "\nwhy " + VALUE + "?";
        Map<String, String> found = Secrets.found(text);

        assertThat(Secrets.redact(text, found, List.of())).isEqualTo(Secrets.redact(text, found));
    }

    /** A large chat, with words and marks as an answer with code has them, and many values to look for. */
    @Test
    void aLargeChatWithManyValuesIsReadInAFewSeconds() {
        Random random = new Random(7);
        String letters = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
        String marks = " .,;:(){}[]=\"'#!-_/\n";
        List<String> values = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            var value = new StringBuilder("Zq!");
            for (int n = 8 + i % 53; value.length() < n;) {
                value.append(letters.charAt(random.nextInt(letters.length())));
            }
            values.add(value.toString());
        }
        var chat = new StringBuilder(2_100_000);
        int planted = 0;
        while (chat.length() < 2_000_000) {
            for (int n = 1 + random.nextInt(9); n > 0; n--) {
                chat.append(letters.charAt(random.nextInt(letters.length())));
            }
            chat.append(marks.charAt(random.nextInt(marks.length())));
            if (random.nextInt(2000) == 0) {
                chat.append(' ').append(values.get(random.nextInt(values.size()))).append(' ');
                planted++;
            }
        }
        BlankedMask mask = mask(values.toArray(String[]::new));
        String text = chat.toString();
        mask.in("warm up " + values.get(0));

        long began = System.nanoTime();
        List<int[]> found = mask.in(text);
        long took = (System.nanoTime() - began) / 1_000_000;

        System.out.println("BlankedMask: " + text.length() + " characters, " + mask.count() + " values, " + found.size()
                + " found in " + took + " ms");
        assertThat(found).hasSize(planted);
        assertThat(took).isLessThan(30_000);
    }
}
