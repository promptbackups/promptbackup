package com.kvn.promptstore.search;

import java.sql.SQLException;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.springframework.dao.DataAccessException;
import com.kvn.promptstore.web.BadRequestException;

/**
 * Builds the WHERE clause, relevance expression, named parameters and snippet strategy for a search. All user input
 * travels as bind parameters; only fixed column names from {@link SearchTarget} and the fixed conditions of
 * {@link ChatContents} are concatenated into SQL.
 *
 * <ul>
 * <li>FULLTEXT: queries with a quote, a standalone OR or a {@code -term} use {@code websearch_to_tsquery}; otherwise
 * letter/number/underscore tokens become ANDed prefix terms ({@code spring boot → spring:* & boot:*}). A query that
 * yields an empty tsquery falls back to scoped substring matching. {@code ^literal}/{@code -^literal} add verbatim
 * substring conditions. Notes always use websearch OR substring over title/content/tags.</li>
 * <li>FUZZY: substring OR {@code word_similarity >= 0.3}; prompt score ×1.2 in ALL scope.</li>
 * <li>EXACT / REGEX: substring / POSIX {@code ~*}; score 2 for primary-text hits, 1 for secondary-only.</li>
 * </ul>
 */
public final class TextSearchSql {

    /** pg_trgm word_similarity threshold for fuzzy mode. */
    public static final String FUZZY_THRESHOLD = "0.3";
    /** What ts_headline puts between the fragments of a snippet. */
    public static final String FRAGMENT_DELIMITER = " … ";
    public static final String HEADLINE_OPTIONS = "StartSel=[[HL]], StopSel=[[/HL]], MaxWords=40, MinWords=15, "
            + "ShortWord=2, MaxFragments=3, FragmentDelimiter=\"" + FRAGMENT_DELIMITER + "\"";

    private static final Pattern WEBSEARCH_SYNTAX = Pattern.compile("\"|(?i:(?:^|\\s)or(?:\\s|$))|(?:^|\\s)-\\S");
    private static final Pattern TOKEN = Pattern.compile("[\\p{L}\\p{N}_]+");

    private TextSearchSql() {
    }

    /** Asks Postgres whether {@code function('english', text)} produces a tsquery without lexemes. */
    @FunctionalInterface
    public interface TsQueryProbe {
        boolean isEmpty(String function, String text);
    }

    /** How result snippets are produced: none (no query), Postgres ts_headline, or a Java window around matches. */
    public enum SnippetKind { NONE, HEADLINE, WINDOW }

    /**
     * @param where    SQL boolean expression (never empty)
     * @param rank     relevance expression, or null when the query cannot be ranked
     * @param params   named bind parameters
     * @param tsquery  tsquery SQL expression for ts_headline (HEADLINE only)
     * @param pattern  Java pattern for window snippets (WINDOW only; may be null = head of text)
     * @param starOrder   the user's own order of starred rows ({@link #starOrder}), or null when rows have no stars
     * @param starredOnly only starred rows match: the Starred list, which shows them in the user's own order
     */
    public record Parts(String where, String rank, Map<String, Object> params, String sortColumn, String idColumn,
            SnippetKind snippets, String tsquery, Pattern pattern, SearchScope scope, String starOrder,
            boolean starredOnly) {

        public String scoreExpression() {
            return rank == null ? "null::float8" : "(" + rank + ")::float8";
        }

        public String orderBy(SortOrder sort) {
            String newest = sortColumn + " desc, " + idColumn + " desc";
            return switch (sort) {
                case AUTO -> rank != null ? "score desc, " + newest
                        : starredOnly && starOrder != null ? starOrder + ", " + newest : newest;
                case RELEVANCE -> rank == null ? newest : "score desc, " + newest;
                case NEWEST -> newest;
                case OLDEST -> sortColumn + " asc, " + idColumn + " asc";
                case CUSTOM -> starOrder == null ? newest : starOrder + ", " + newest;
            };
        }

        /** Adds one more AND condition with its bind parameter. */
        public Parts and(String condition, String param, Object value) {
            Map<String, Object> merged = new HashMap<>(params);
            merged.put(param, value);
            return new Parts("(" + where + ") and " + condition, rank, merged, sortColumn, idColumn, snippets, tsquery,
                    pattern, scope, starOrder, starredOnly);
        }
    }

    public static Parts build(SearchTarget t, SearchCriteria c, TsQueryProbe probe) {
        List<String> where = new ArrayList<>();
        Map<String, Object> params = new HashMap<>();
        String a = t.alias();

        if (c.workspaceId() != null) {
            where.add(a + ".workspace_id = :workspaceId");
            params.put("workspaceId", c.workspaceId());
        }
        if (c.aiTools()) { // chats and notes alike; a chat also by its conversation
            where.add(t == SearchTarget.PROMPTS ? com.kvn.promptstore.workspace.AiHidden.readableChat(a)
                    : com.kvn.promptstore.workspace.AiHidden.readable(a));
        }
        if (t.hasModel() && c.model() != null) {
            where.add(a + ".model = :model");
            params.put("model", c.model());
        }
        if (t.hasModel() && c.source() != null) { // chats only, like the model
            where.add(a + ".source = :source");
            params.put("source", c.source());
        }
        if (!c.tags().isEmpty()) {
            where.add(a + ".tags @> cast(:tags as text[])");
            params.put("tags", c.tags().toArray(String[]::new));
        }
        if (c.from() != null) {
            where.add(a + ".created_at >= :fromTs");
            params.put("fromTs", c.from().atOffset(ZoneOffset.UTC));
        }
        if (c.to() != null) {
            where.add(a + ".created_at < :toTs");
            params.put("toTs", c.to().atOffset(ZoneOffset.UTC));
        }
        if (t.hasStars() && c.starred()) {
            where.add(a + ".starred_at is not null");
        }
        if (t.hasContents()) {
            for (ContentKind kind : c.contains()) {
                where.add(ChatContents.condition(kind, a));
            }
        }

        String rank = null;
        SnippetKind snippets = SnippetKind.NONE;
        String tsquery = null;
        Pattern pattern = null;
        String q = c.q().strip();
        SearchScope scope = c.scope();

        switch (c.mode()) {
            case FULLTEXT -> {
                ParsedQuery parsed = SearchQueryParser.parse(q);
                String fts = parsed.ftsText();
                if (!fts.isBlank()) {
                    boolean websearch = t.substringInFulltext() || WEBSEARCH_SYNTAX.matcher(fts).find();
                    String function = websearch ? "websearch_to_tsquery" : "to_tsquery";
                    String text = websearch ? fts : prefixTerms(fts);
                    boolean empty = text.isEmpty() || probe.isEmpty(function, text);
                    String substring = substringCondition(t, scope, "ftsub");
                    if (empty) {
                        where.add(substring);
                        params.put("ftsub", like(fts));
                        rank = primaryHitScore(t, scope, col -> col + " ilike :ftsub escape '\\'");
                        snippets = SnippetKind.WINDOW;
                        pattern = Snippets.literal(fts);
                    } else {
                        tsquery = function + "('english', :fts)";
                        String tsv = switch (scope) {
                            case ALL -> t.docTsv();
                            case PROMPT -> t.primaryTsv();
                            case RESPONSE -> t.secondaryTsv();
                        };
                        if (t.substringInFulltext()) {
                            where.add("(" + tsv + " @@ " + tsquery + " or " + substring + ")");
                            params.put("ftsub", like(fts));
                        } else {
                            where.add(tsv + " @@ " + tsquery);
                        }
                        params.put("fts", text);
                        rank = "ts_rank_cd(" + tsv + ", " + tsquery + ", 32)";
                        snippets = SnippetKind.HEADLINE;
                    }
                }
                for (int i = 0; i < parsed.mustContain().size(); i++) {
                    String name = "lit" + i;
                    where.add(anyColumn(t, scope, col -> col + " ilike :" + name + " escape '\\'"));
                    params.put(name, like(parsed.mustContain().get(i)));
                }
                for (int i = 0; i < parsed.mustNotContain().size(); i++) {
                    String name = "nlit" + i;
                    where.add("not " + anyColumn(t, scope, col -> col + " ilike :" + name + " escape '\\'"));
                    params.put(name, like(parsed.mustNotContain().get(i)));
                }
                if (snippets == SnippetKind.NONE && !parsed.mustContain().isEmpty()) {
                    snippets = SnippetKind.WINDOW;
                    pattern = Pattern.compile(String.join("|", parsed.mustContain().stream().map(Pattern::quote).toList()),
                            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
                }
            }
            case FUZZY -> {
                if (!q.isEmpty()) {
                    where.add(anyColumn(t, scope, col -> "(" + col + " ilike :fuzzysub escape '\\' or :fuzzy <% " + col + ")"));
                    rank = switch (scope) {
                        case ALL -> "greatest(1.2 * word_similarity(:fuzzy, " + t.primaryText()
                                + "), word_similarity(:fuzzy, " + t.secondaryText() + "))";
                        case PROMPT -> "word_similarity(:fuzzy, " + t.primaryText() + ")";
                        case RESPONSE -> "word_similarity(:fuzzy, " + t.secondaryText() + ")";
                    };
                    params.put("fuzzy", q);
                    params.put("fuzzysub", like(q));
                    snippets = SnippetKind.WINDOW;
                    pattern = Snippets.tokens(q);
                }
            }
            case EXACT -> {
                if (!q.isEmpty()) {
                    where.add(anyColumn(t, scope, col -> col + " ilike :pattern escape '\\'"));
                    params.put("pattern", like(q));
                    rank = primaryHitScore(t, scope, col -> col + " ilike :pattern escape '\\'");
                    snippets = SnippetKind.WINDOW;
                    pattern = Snippets.literal(q);
                }
            }
            case REGEX -> {
                if (!q.isEmpty()) {
                    try {
                        pattern = Pattern.compile(q, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
                    } catch (PatternSyntaxException e) {
                        throw new BadRequestException("Invalid regular expression: " + e.getDescription());
                    }
                    where.add(anyColumn(t, scope, col -> col + " ~* :regex"));
                    params.put("regex", q);
                    rank = primaryHitScore(t, scope, col -> col + " ~* :regex");
                    snippets = SnippetKind.WINDOW;
                }
            }
        }
        return new Parts(where.isEmpty() ? "true" : String.join(" and ", where), rank, params, t.sortColumn(),
                a + ".id", snippets, tsquery, pattern, scope, t.hasStars() ? starOrder(a) : null,
                t.hasStars() && c.starred());
    }

    /**
     * The user's own order of the starred chats (rows of {@code alias}): the starred ones first, by their place, lowest
     * first, then those without a place (starred before there were places), newest star first. A chat whose star was
     * taken off keeps its place for a star given back, but it counts only while the chat is starred. Callers add the
     * newest-first tie-break, as the Starred list does.
     */
    public static String starOrder(String alias) {
        return alias + ".starred_at is null, (case when " + alias + ".starred_at is not null then " + alias
                + ".star_rank end) asc nulls last, " + alias + ".starred_at desc";
    }

    /** "spring boot" → "spring:* & boot:*" (tokens are letters/numbers/underscore only, so always valid syntax). */
    static String prefixTerms(String text) {
        List<String> terms = new ArrayList<>();
        Matcher m = TOKEN.matcher(text);
        while (m.find()) {
            terms.add(m.group() + ":*");
        }
        return String.join(" & ", terms);
    }

    /** Maps Postgres "invalid regular expression" (SQLSTATE 2201B) to a 400; rethrows anything else. */
    public static RuntimeException translate(DataAccessException e) {
        Throwable cause = e.getMostSpecificCause();
        if (cause instanceof SQLException sql && "2201B".equals(sql.getSQLState())) {
            String message = sql.getMessage() == null ? "invalid regular expression" : sql.getMessage();
            return new BadRequestException(message.replaceFirst("^ERROR: ", "").lines().findFirst().orElse(message));
        }
        return e;
    }

    static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static String like(String s) {
        return "%" + escapeLike(s) + "%";
    }

    /** Substring match over the scoped text columns (notes: also over joined tags). */
    private static String substringCondition(SearchTarget t, SearchScope scope, String param) {
        String base = anyColumn(t, scope, col -> col + " ilike :" + param + " escape '\\'");
        return t.substringInFulltext()
                ? "(" + base + " or " + t.tagsText() + " ilike :" + param + " escape '\\')" : base;
    }

    /** 2 when the primary text (prompt/title) matches, otherwise 1. */
    private static String primaryHitScore(SearchTarget t, SearchScope scope, Function<String, String> condition) {
        return switch (scope) {
            case ALL -> "case when " + condition.apply(t.primaryText()) + " then 2 else 1 end";
            case PROMPT -> "2";
            case RESPONSE -> "1";
        };
    }

    private static String anyColumn(SearchTarget t, SearchScope scope, Function<String, String> condition) {
        return switch (scope) {
            case ALL -> "(" + condition.apply(t.primaryText()) + " or " + condition.apply(t.secondaryText()) + ")";
            case PROMPT -> "(" + condition.apply(t.primaryText()) + ")";
            case RESPONSE -> "(" + condition.apply(t.secondaryText()) + ")";
        };
    }
}
