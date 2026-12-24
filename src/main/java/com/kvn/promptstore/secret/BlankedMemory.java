package com.kvn.promptstore.secret;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import com.kvn.promptstore.prompt.PromptService;
import com.kvn.promptstore.support.Text;

/**
 * What was blanked out on this PC, as Sync to cloud needs it: a SHA-256 and a length each ({@code secret_blanked}),
 * never a value. The desktop's only: the cloud sends nothing on. Rows are only added.
 */
@Repository
@Profile("!cloud")
public class BlankedMemory {

    /**
     * The most a backup may fill the table to, and with how many different lengths: sync hashes a stretch of every
     * kept length at every word of every chat it sends, so a made-up file must not make that endless.
     */
    private static final int MOST_RESTORED = 10_000;
    private static final int MOST_LENGTHS = 200;

    private final JdbcClient jdbc;

    public BlankedMemory(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public int count() {
        return jdbc.sql("select count(*) from secret_blanked").query(Integer.class).single();
    }

    public List<BlankedMask.Kept> all() {
        return jdbc.sql("select fingerprint, length from secret_blanked order by fingerprint")
                .query((rs, n) -> new BlankedMask.Kept(rs.getString(1), rs.getInt(2))).list();
    }

    /** Finds them in a text. */
    public BlankedMask mask() {
        return new BlankedMask(all());
    }

    /**
     * Keeps what Sync to cloud needs of values about to be blanked out: their {@link BlankedMask#forms}, what a name
     * cut to fit holds of one, and one a tag its user chose holds in small letters. Call it while the texts still hold
     * them.
     */
    void keep(Collection<String> values) {
        List<String> names = jdbc.sql("""
                select conversation_title from prompt_entry
                where right(conversation_title, 1) = :cut or char_length(conversation_title) >= :longest
                union
                select title from note where right(title, 1) = :cut""")
                .param("cut", "…").param("longest", PromptService.MAX_CONVERSATION_TITLE - 1)
                .query(String.class).list();
        List<String> tags = jdbc.sql("""
                select t from prompt_entry, unnest(tags) t where not t = any(auto_tags)
                union
                select t from note, unnest(tags) t where not t = any(auto_tags)""").query(String.class).list();
        Set<String> forms = new LinkedHashSet<>();
        for (String value : values) {
            Set<String> whole = BlankedMask.forms(value);
            forms.addAll(whole);
            for (String form : whole) {
                names.forEach(name -> cutOff(name, form, forms));
                String small = form.toLowerCase(Locale.ROOT); // a tag is kept in small letters
                if (!Secrets.wordOrName(small) && tags.stream().anyMatch(tag -> tag.contains(small))) {
                    forms.add(small);
                }
            }
        }
        forms.forEach(form -> add(Text.sha256(form), form.length()));
    }

    /**
     * Adds the beginning of {@code value} that a name ends with, where it was cut in the middle of it; not one that
     * reads like a word or a name in code, which a name may end with by chance: every such word would be masked.
     */
    private static void cutOff(String name, String value, Set<String> forms) {
        int end = name.endsWith("…") ? name.length() - 1 : name.length();
        for (int n = Math.min(value.length() - 1, end); n >= BlankedMask.SHORTEST; n--) {
            if (name.regionMatches(end - n, value, 0, n) && !Secrets.midWord(name, end - n)) {
                String part = name.substring(end - n, end).strip();
                if (part.length() >= BlankedMask.SHORTEST && !Secrets.wordOrName(part)) {
                    forms.add(part);
                }
                return;
            }
        }
    }

    /**
     * As a backup holds them. One that cannot be right is left out, and so is what would bring the table past
     * {@value #MOST_RESTORED} rows or {@value #MOST_LENGTHS} lengths, what is already in it included.
     */
    public void restore(List<BlankedMask.Kept> kept) {
        int rows = count();
        Set<Integer> lengths = new HashSet<>(
                jdbc.sql("select distinct length from secret_blanked").query(Integer.class).list());
        for (BlankedMask.Kept k : kept) {
            if (rows >= MOST_RESTORED) {
                return;
            }
            boolean possible = k != null && k.sha256() != null && k.sha256().matches("[0-9a-f]{64}")
                    && k.length() >= BlankedMask.SHORTEST && k.length() <= BlankedMask.LONGEST;
            if (possible && (lengths.contains(k.length()) || lengths.size() < MOST_LENGTHS)
                    && add(k.sha256(), k.length())) {
                rows++;
                lengths.add(k.length());
            }
        }
    }

    /** Whether it is new. */
    private boolean add(String sha256, int length) {
        return jdbc.sql("insert into secret_blanked (fingerprint, length) values (?, ?) on conflict do nothing")
                .params(sha256, length).update() == 1;
    }
}
