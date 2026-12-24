package com.kvn.promptstore.secret;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.kvn.promptstore.support.Batches;
import com.kvn.promptstore.support.Text;

/**
 * Finds keys, tokens and passwords pasted into a chat, on this PC: the well-known shapes of API keys (OpenAI,
 * Anthropic, AWS, GitHub, Google, Slack, Stripe...), private key blocks, login tokens, passwords in connection strings,
 * {@code PASSWORD=...} / {@code "api_key": "..."} lines, {@code password=...} and {@code password: ...} in mid-line,
 * command lines ({@code PGPASSWORD=...}, {@code --password=...}, {@code curl -u}, {@code mysql -p}, {@code net use})
 * and "the password is ..." when what follows is not a word. It leaves alone what is plainly a placeholder, a
 * documentation example ({@code your-api-key}, {@code ${DB_PASSWORD}}, {@code AKIA...EXAMPLE}) or a piece of code
 * ({@code password=user.password}), and its own {@code [... removed]} notes, so a value it blanked out is never found
 * again.
 *
 * <p>Positions count UTF-16 code units, as Java and JavaScript do. Every pattern is bounded and possessive, so a text
 * of any size is read in one pass. Change {@link #VERSION} whenever what it finds changes: the background job then
 * checks every saved exchange again.
 */
public final class Secrets {

    /** The detector's version: exchanges checked by an older one are checked again in the background. */
    public static final short VERSION = 4;

    /** How much text the list shows on each side of a value (code units). */
    static final int AROUND = 50;

    /** What stands in for another secret inside the text shown around a value. */
    static final String MASK = "•••";

    /** A value found in a text: its kind (see {@link #label}) and where it is ({@code end} exclusive). */
    public record Finding(String kind, int start, int end) {
    }

    /** The text on each side of a value, on its line, other secrets masked; "…" where it was cut. */
    public record Around(String before, String after) {
    }

    private static final Map<String, String> LABELS = Map.ofEntries(
            Map.entry("private-key", "Private key"),
            Map.entry("aws-access-key", "AWS access key"),
            Map.entry("aws-secret-key", "AWS secret key"),
            Map.entry("promptbackup-token", "PromptBackup token"),
            Map.entry("github-token", "GitHub token"),
            Map.entry("gitlab-token", "GitLab token"),
            Map.entry("anthropic-key", "Anthropic API key"),
            Map.entry("openai-key", "OpenAI API key"),
            Map.entry("google-api-key", "Google API key"),
            Map.entry("slack-webhook", "Slack webhook"),
            Map.entry("slack-token", "Slack token"),
            Map.entry("stripe-key", "Stripe key"),
            Map.entry("huggingface-token", "Hugging Face token"),
            Map.entry("npm-token", "npm token"),
            Map.entry("sendgrid-key", "SendGrid key"),
            Map.entry("azure-key", "Azure storage key"),
            Map.entry("jwt", "Login token (JWT)"),
            Map.entry("bearer-token", "Bearer token"),
            Map.entry("basic-auth", "Login (Basic auth)"),
            Map.entry("api-key", "API key"),
            Map.entry("connection-password", "Password in a connection string"),
            Map.entry("password", "Password"),
            Map.entry("secret", "Secret value"));

    /** A pattern, which of its groups is the value (0 = all of it), and what else that value must be to count. */
    private record Rule(String kind, Pattern pattern, int group, Predicate<String> also) {
    }

    private static Rule rule(String kind, String regex, int group) {
        return rule(kind, regex, group, value -> true);
    }

    private static Rule rule(String kind, String regex, int group, Predicate<String> also) {
        return new Rule(kind, Pattern.compile(regex), group, also);
    }

    /** The names a line like {@code DB_PASSWORD=...} or {@code "client_secret": "..."} ends its key with. */
    private static final String KEY_NAME =
            "(password|passwd|pwd|secret|token|api_?key|apikey|access_?key|private_?key|auth_?key|client_?secret|secret_?key)";

    /** The same names as a long option writes them, as in {@code --api-key=...}. */
    private static final String OPTION_NAME =
            "(password|passwd|pwd|secret|token|api-?key|access-?key|private-?key|auth-?key|secret-?key)";

    /** A value nobody quoted, on a command line or in a sentence, without the punctuation that follows it there. */
    private static final String BARE = "([^\\s\"'`;&|<>]{7,199}[^\\s\"'`;&|<>.,:)\\]}])";

    /** The same in mid-line, where a comma also ends it: the next argument or field follows. */
    private static final String MID_LINE = "([^\\s\"'`;,&|<>]{7,199}[^\\s\"'`;,&|<>.:?)\\]}*_])";

    /** What follows "the password is". */
    private static final String SAID = "([^\\s\"'`<>]{7,199}[^\\s\"'`<>.,;:?)\\]}*_])";

    /**
     * What a command takes as a password, after {@code -p}, {@code user:} and the like: quoted or not. It may be
     * shorter than elsewhere, as its place already says what it is.
     */
    private static final String FLAG_VALUE = "((?<=\")[^\"\\r\\n]{5,199}+(?=\")|(?<=')[^'\\r\\n]{5,199}+(?=')"
            + "|(?<![\"'])[^\\s\"'`;&|<>]{4,199}[^\\s\"'`;&|<>.,:)\\]}])";

    // Each rule below first looks for the letter its word starts with: most places in a text are then passed at once.

    /** {@code curl ... -u}, also over lines continued with {@code \}, {@code `} or {@code ^}. */
    private static final String CURL_USER = "(?=[cC])(?<![A-Za-z0-9_.-])(?i:curl)(?:\\.exe)?+(?![A-Za-z0-9_.-])"
            + "(?:[^\\r\\n]{0,300}+(?<=[\\\\`^])\\r?\\n){0,10}?[^\\r\\n|]{0,300}?[ \\t]"
            + "(?:-[A-Za-z]{0,6}?[uU]|--(?:proxy-)?user(?:=|(?=[ \\t])))[ \\t]*+";

    /** {@code net use} and what comes before the part asked for. */
    private static final String NET_USE =
            "(?=[nN])(?<![A-Za-z0-9_.-])(?i:net(?:\\.exe)?+[ \\t]++use)[ \\t][^\\r\\n|]{0,300}?(?<=[ \\t])";

    /** The names in mid-line before {@code =}: those of {@link #KEY_NAME}, and "pw" on its own. */
    private static final String MID_NAME = "(password|passwd|pwd|(?<![A-Za-z])pw|secret|token|api_?key|apikey"
            + "|access_?key|private_?key|auth_?key|client_?secret|secret_?key)";

    /** The names before {@code :} in mid-line: fewer, as "token:" and "secret:" often stand in ordinary text. */
    private static final String COLON_NAME = "(password|passwd|passcode|pwd|(?<![A-Za-z])pw|api[_ -]?key"
            + "|client[_-]?secret|secret[_-]?key)";

    /** In order: a value two rules find counts once, as the earlier (more specific) kind. */
    private static final List<Rule> RULES = List.of(
            rule("aws-access-key", "\\b(?:AKIA|ASIA|ABIA|ACCA)[0-9A-Z]{16}+(?![0-9A-Za-z])", 0),
            rule("aws-secret-key", "(?i)\\baws_?secret_?access_?key[\"']?[ \\t]*[:=][ \\t]*[\"']?([A-Za-z0-9/+=]{40}+)"
                    + "(?![A-Za-z0-9/+=])", 1),
            rule("github-token", "\\b(?:(?:ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{36,255}+|github_pat_[A-Za-z0-9_]{60,255}+)"
                    + "(?![A-Za-z0-9_])", 0),
            rule("promptbackup-token", "\\bpbk_[A-Za-z0-9_-]{43}(?![A-Za-z0-9_-])", 0),
            rule("gitlab-token", "\\bglpat-[A-Za-z0-9_-]{20,64}+(?![A-Za-z0-9_-])", 0),
            rule("anthropic-key", "\\bsk-ant-[A-Za-z0-9_-]{32,300}+(?![A-Za-z0-9_-])", 0),
            rule("openai-key", "\\bsk-(?:(?:proj|svcacct|admin)-[A-Za-z0-9_-]{20,300}+(?![A-Za-z0-9_-])"
                    + "|[A-Za-z0-9]{20}T3BlbkFJ[A-Za-z0-9]{20}(?![A-Za-z0-9]))", 0),
            rule("google-api-key", "\\bAIza[0-9A-Za-z_-]{35}(?![0-9A-Za-z_-])", 0),
            rule("slack-webhook", "https://hooks\\.slack\\.com/(?:services|workflows|triggers)/[A-Za-z0-9/_-]{20,300}+", 0),
            rule("slack-token", "\\bxox[abposr]-[A-Za-z0-9-]{10,200}+(?![A-Za-z0-9-])", 0),
            rule("stripe-key", "\\b(?:sk|rk)_live_[A-Za-z0-9]{16,200}+(?![A-Za-z0-9])", 0),
            rule("huggingface-token", "\\bhf_[A-Za-z0-9]{30,100}+(?![A-Za-z0-9])", 0),
            rule("npm-token", "\\bnpm_[A-Za-z0-9]{36}(?![A-Za-z0-9])", 0),
            rule("sendgrid-key", "\\bSG\\.[A-Za-z0-9_-]{22}\\.[A-Za-z0-9_-]{43}(?![A-Za-z0-9_-])", 0),
            rule("azure-key", "(?i)\\b(?:AccountKey|SharedAccessKey)=([A-Za-z0-9+/]{30,100}+={0,2})", 1),
            rule("jwt", "\\beyJ[A-Za-z0-9_-]{10,2000}+\\.eyJ[A-Za-z0-9_-]{10,4000}+\\.[A-Za-z0-9_-]{10,2000}+", 0),
            rule("bearer-token", "(?i)\\bauthorization:[ \\t]*bearer[ \\t]+([A-Za-z0-9._~+/=-]{20,500}+)", 1),
            rule("basic-auth", "(?i)\\bauthorization:[ \\t]*basic[ \\t]+([A-Za-z0-9+/]{8,500}+={0,2})", 1),
            rule("api-key", "\\bsk-[A-Za-z0-9]{32,200}+(?![A-Za-z0-9_-])", 0),
            rule("connection-password", "(?i)\\b(?:postgres(?:ql)?|mysql|mariadb|mongodb(?:\\+srv)?|rediss?|amqps?|mssql"
                    + "|sqlserver|s?ftp|smtps?|https?|ldaps?)://[^\\s:/@'\"<>]{1,100}+:([^\\s@/'\"<>]{1,200}+)@", 1),
            rule("connection-password", "(?i)[?&;](?:password|pwd|pass)=([^&\\s;'\"<>]{4,200}+)", 1),
            // KEY=value on a line of its own (.env, shell, YAML): the key's name ends with a secret's name
            rule("password|secret", "(?im)^[ \\t]*(?:export[ \\t]+|set[ \\t]+|\\$env:)?[A-Za-z0-9_.-]*?" + KEY_NAME
                    + "\\d*[ \\t]*[=:][ \\t]*([\"']?)([^\\s\"'`#][^\\s\"'`]{7,199}+)\\2[ \\t]*(?:#.*)?$", 3,
                    Secrets::givenOnItsOwnLine),
            // "key": "value" or key = 'value' anywhere (JSON, code)
            rule("password|secret", "(?i)" + KEY_NAME + "\\d*[\"']?[ \\t]*(?:=|:|=>|:=)[ \\t]*([\"'])([^\"'\\s]{8,200}+)\\2",
                    3),
            // the same inside a string that is itself quoted: password=\"...\" or \"client_secret\": \"...\"
            rule("password|secret", "(?i)" + KEY_NAME + "\\d*(?:\\\\{0,3}+[\"'])?[ \\t]*(?::=|=>|=|:)[ \\t]*"
                    + "(\\\\{1,3}+[\"'])([^\"'\\s]{8,200}?)\\2", 3),
            // NAME=value with an environment variable's name, anywhere: before a command, after docker -e, in a list
            rule("password|secret", "(?<![A-Za-z0-9_.$-])[A-Z0-9_]{0,100}?" + KEY_NAME.toUpperCase(Locale.ROOT)
                    + "\\d*+=" + BARE, 2, Secrets::givenOnACommandLine),
            rule("password|secret", "(?i)(?<![a-z0-9-])--(?:[a-z0-9]{1,30}+-){0,5}?" + OPTION_NAME + "=[\"']?+" + BARE,
                    2, Secrets::givenOnACommandLine),
            // curl -u "name:password", curl -u name:password
            rule("password", CURL_USER + "([\"'])[^:\"'\\r\\n]{1,100}+:([^\"'\\r\\n]{5,199}+)\\1", 2,
                    Secrets::givenAfterAFlag),
            rule("password", CURL_USER + "[^\\s:\"'`;&|<>]{1,100}+:[\"']?+" + FLAG_VALUE, 1, Secrets::givenAfterAFlag),
            // mysql -ppassword: with no space, as a space would make it the database's name
            rule("password", "(?=[mM])(?<![A-Za-z0-9_.-])(?i:mysql|mariadb)"
                    + "(?:dump|admin|import|check|show|slap|-dump|-admin)?+"
                    + "(?:\\.exe)?+(?=[ \\t])[^\\r\\n|]{0,300}?[ \\t]-p[\"']?+" + FLAG_VALUE, 1,
                    Secrets::givenAfterAFlag),
            // net use \\server\share password /user:name, or with the password after the name
            rule("password", NET_USE + "(?![\\\\/])([^\\s\"'`;&|<>]{4,199}[^\\s\"'`;&|<>.,:)\\]}])[ \\t]++(?i:/user:)",
                    1, Secrets::givenAfterAFlag),
            rule("password", NET_USE + "([\"'])(?![\\\\/])([^\"'\\r\\n]{5,199}+)\\1[ \\t]++(?i:/user:)", 2,
                    Secrets::givenAfterAFlag),
            rule("password", NET_USE + "(?i:/user:)(?:\"[^\"\\r\\n]{1,100}+\"|[^\\s\"]{1,100}+)[ \\t]++[\"']?+"
                    + "(?![\\\\/])" + FLAG_VALUE, 1, Secrets::givenAfterAFlag),
            // password=... in mid-line; not the tokens that page through a list
            rule("password|secret", "(?i)(?=[pstakc])" + MID_NAME
                    + "(?<!(?:page|next|skip|continuation|sync)[_-]?token)\\d*+[ \\t]*+=(?!=)[ \\t]*+[\"']?+(?!#)"
                    + MID_LINE, 2, Secrets::givenInMidLine),
            // password: ... in mid-line, also in Markdown's bold
            rule("password|secret", "(?i)(?=[pacs])" + COLON_NAME + "\\d*+[*_]{0,3}+[ \\t]*+:(?![:=])[ \\t]*+"
                    + "[`\"'*_]{0,3}+[ \\t]*+[`\"'*_]{0,3}+(?!#)" + MID_LINE, 2, Secrets::writtenAfterAColon),
            rule("password", "(?i)(?=p)(?<![A-Za-z])(?:password|passwd|passcode|pwd|pw)[*_`]{0,3}+[ \\t]++is\\b"
                    + "[ \\t]*+:?+[ \\t]*+[`\"'*_]{0,3}+" + SAID, 1, Secrets::saidInASentence));

    /** A name in code, such as {@code config.apiToken}: where a secret is, not the secret. */
    private static final Pattern CODE_REFERENCE =
            Pattern.compile("[A-Za-z_][A-Za-z0-9_]*+(?:\\.[A-Za-z_][A-Za-z0-9_]*+)++");

    /** A call or an index written out, such as {@code z.string().min(8)} or {@code argv[1]}. */
    private static final Pattern CODE_CALL = Pattern.compile(
            "[A-Za-z_][A-Za-z0-9_-]*+(?:\\.[A-Za-z_][A-Za-z0-9_-]*+)*+[(\\[].*[)\\]]");

    /** The start of an index, cut off at the quote of {@code form['password']}. */
    private static final Pattern CODE_INDEX = Pattern.compile("[A-Za-z_][A-Za-z0-9_.]*+\\[.*");

    /**
     * A variable's name, such as {@code newPassword2}, {@code hashed_password}, {@code DB_PASSWORD_2} or
     * {@code password2}.
     */
    private static final Pattern VARIABLE = Pattern.compile("(?:[a-z]++(?:[A-Z][a-z]*+)++"
            + "|_*+[a-z]++(?:_[A-Za-z]*+)++|[A-Z]++(?:_[A-Z]*+)++"
            + "|[a-z]*?(?:password|passwd|pwd|secret|token|apikey|accesskey|privatekey|input)[a-z]*+)\\d{0,3}+");

    /** An algorithm or a column type, and what is named after it: {@code base64encoded}, {@code VARCHAR255}. */
    private static final Pattern ALGORITHM = Pattern.compile("(?i)(?:sha-?\\d++|md5|aes-?\\d++|base(?:64|32|58)"
            + "|utf-?\\d++|n?varchar\\d*+|pbkdf2|argon2(?:id|i|d)?|bcrypt)(?:[a-z_-]*+|\\(.*+)");

    private static final Pattern KEY_WORD = Pattern.compile("(?i)pass|pwd|secret|token|key");

    /** A port handed on by {@code docker run -p}, such as {@code 127.0.0.1:3306:3306/tcp}. */
    private static final Pattern PORTS = Pattern.compile("[0-9.:-]++(?:/(?:tcp|udp))?+");

    private static final Pattern EMAIL = Pattern.compile("[^@\\s]+@[^@\\s]+\\.[A-Za-z]{2,}");

    /** A word or number of the kind joined up in {@code base64-encoded}, {@code SHA-256} or {@code DB_PASSWORD_2}. */
    private static final String WORD = "(?:[A-Za-z]++(?:\\d{1,3}+[a-z]{0,3}+)?+|\\d{1,4}+[A-Za-z]*+)";

    private static final Pattern JOINED_WORDS = Pattern.compile(WORD + "(?:[-_./]" + WORD + ")++");

    /** The words before "PRIVATE KEY" are bounded: Java's regex recurses once for each, and many overflow the stack. */
    private static final Pattern PRIVATE_KEY_HEADER =
            Pattern.compile("-----BEGIN ((?:[A-Z0-9]{1,20}+ ){0,5})PRIVATE KEY( BLOCK)?-----");
    private static final int PRIVATE_KEY_MAX = 20_000;

    /** Words and marks that make a value a placeholder or a documentation example, not someone's real secret. */
    private static final Pattern PLACEHOLDER = Pattern.compile(
            "(?i)example|your|placeholder|dummy|sample|redacted|removed|changeme|change_me|xxxx|\\*\\*\\*|\\.\\.\\.|…"
                    + "|<|>|\\$\\{|\\{\\{|_here|-here");

    /** The well-known example token of jwt.io, in many tutorials. */
    private static final String JWT_IO_EXAMPLE = "eyJzdWIiOiIxMjM0NTY3ODkwIiwibmFtZSI6IkpvaG4gRG9lIi";

    private static final Set<String> PLACEHOLDER_PASSWORDS = Set.of("password", "pass", "passwd", "pwd", "pw", "secret",
            "changeme", "mypassword", "yourpassword", "1password"); // 1Password: where one is kept

    private Secrets() {
    }

    /**
     * Every secret in the first {@link Batches#MAX_CHARS} characters of the text, in the order they appear; never two
     * for the same characters.
     */
    public static List<Finding> find(String whole) {
        return whole == null ? List.of() : scan(Batches.head(whole));
    }

    private static List<Finding> scan(String text) {
        if (text.length() < 8) {
            return List.of();
        }
        List<Finding> found = new ArrayList<>(privateKeys(text));
        TreeMap<Integer, Integer> taken = new TreeMap<>(); // start to end of each finding, none overlapping
        found.forEach(f -> taken.put(f.start(), f.end()));
        for (Rule rule : RULES) {
            Matcher m = rule.pattern().matcher(text);
            while (m.find()) {
                int start = m.start(rule.group());
                int end = m.end(rule.group());
                String value = text.substring(start, end);
                String kind = rule.kind().equals("password|secret") ? typed(m.group(1)) : rule.kind();
                var before = taken.lowerEntry(end);
                boolean free = before == null || before.getValue() <= start;
                if (free && rule.also().test(value) && looksReal(kind, value)) {
                    found.add(new Finding(kind, start, end));
                    taken.put(start, end);
                }
            }
        }
        found.sort(Comparator.comparingInt(Finding::start));
        return Collections.unmodifiableList(found);
    }

    /** {@code -----BEGIN ... PRIVATE KEY-----} blocks with a real body, read in one pass over the text. */
    private static List<Finding> privateKeys(String text) {
        if (!text.contains("PRIVATE KEY")) { // a PGP one ends "PRIVATE KEY BLOCK-----"
            return List.of();
        }
        List<Integer> ends = new ArrayList<>();
        for (int at = text.indexOf("-----END "); at >= 0; at = text.indexOf("-----END ", at + 1)) {
            ends.add(at);
        }
        List<Finding> found = new ArrayList<>();
        Matcher header = PRIVATE_KEY_HEADER.matcher(text);
        int from = 0;
        while (from < text.length() && header.find(from)) {
            int bodyStart = header.end();
            from = bodyStart;
            String endMarker = "-----END " + header.group(1) + "PRIVATE KEY" + (header.group(2) == null ? "" : " BLOCK")
                    + "-----";
            int i = Collections.binarySearch(ends, bodyStart);
            int next = i >= 0 ? i : -i - 1;
            if (next >= ends.size()) {
                break;
            }
            int endAt = ends.get(next);
            if (endAt - bodyStart > PRIVATE_KEY_MAX) {
                continue;
            }
            String body = text.substring(bodyStart, endAt);
            if (text.startsWith(endMarker, endAt)
                    && body.replaceAll("[^A-Za-z0-9+/=]", "").length() >= 64 && !PLACEHOLDER.matcher(body).find()) {
                found.add(new Finding("private-key", header.start(), endAt + endMarker.length()));
                from = endAt + endMarker.length();
            }
        }
        return found;
    }

    private static boolean looksReal(String kind, String value) {
        if (PLACEHOLDER.matcher(value).find() || value.contains(JWT_IO_EXAMPLE)
                || value.chars().distinct().count() < 5) {
            return false;
        }
        boolean typed = kind.equals("password") || kind.equals("secret") || kind.equals("connection-password");
        if (!typed) {
            return true;
        }
        if ("$%<[{(@*/~.".indexOf(value.charAt(0)) >= 0 || value.matches("[A-Za-z]:\\\\.*") || value.contains("://")
                || PLACEHOLDER_PASSWORDS.contains(value.toLowerCase(Locale.ROOT))) {
            return false;
        }
        if (kind.equals("connection-password")) {
            return true;
        }
        // code, not a value: the rest of a comparison (PASSWORD==typed) or an optional chain (user?.apiToken)
        if (value.startsWith("=") || value.contains("?.") || value.chars().allMatch(Character::isDigit)) {
            return false;
        }
        boolean letter = value.chars().anyMatch(Character::isLetter);
        boolean other = value.chars().anyMatch(c -> !Character.isLetter(c));
        return value.length() >= 20 || (letter && other);
    }

    private static boolean symbol(int c) {
        return "!@#$%^&*+=?~".indexOf(c) >= 0;
    }

    private static boolean digitOrSymbol(String value) {
        return value.chars().anyMatch(c -> Character.isDigit(c) || symbol(c));
    }

    /** A value after {@code NAME=} or {@code --password=}: with a digit or a symbol, and not a piece of code. */
    private static boolean givenOnACommandLine(String value) {
        return value.indexOf('(') < 0 && !CODE_REFERENCE.matcher(value).matches() && digitOrSymbol(value);
    }

    /** The value without the {@code !} or {@code ?} after it: "incorrect!" is still a word. */
    private static String withoutMarks(String value) {
        return value.replaceFirst("[!?]++$", "");
    }

    /** What follows "the password is": not a word, an address or joined-up words, which say something about it. */
    private static boolean saidInASentence(String value) {
        String core = withoutMarks(value);
        return !EMAIL.matcher(core).matches() && !ALGORITHM.matcher(core).matches()
                && (core.chars().anyMatch(Secrets::symbol)
                        || core.chars().anyMatch(Character::isDigit) && !JOINED_WORDS.matcher(core).matches());
    }

    /** A piece of code in mid-line rather than a value: a call, an index, a variable. */
    private static boolean codeInMidLine(String value) {
        String core = withoutMarks(value);
        return value.indexOf('(') >= 0 || CODE_REFERENCE.matcher(core).matches() || CODE_INDEX.matcher(core).matches()
                || VARIABLE.matcher(core).matches() || ALGORITHM.matcher(core).matches();
    }

    /** A value after {@code password=} in mid-line: as on a command line, and not code. */
    private static boolean givenInMidLine(String value) {
        return givenOnACommandLine(value) && !codeInMidLine(value);
    }

    /** A value after {@code password:} in mid-line: as said in a sentence, and not code. */
    private static boolean writtenAfterAColon(String value) {
        return saidInASentence(value) && !codeInMidLine(value);
    }

    /** A password a command is given: with a digit or a symbol, and not a port number's mapping. */
    private static boolean givenAfterAFlag(String value) {
        return digitOrSymbol(value) && !PORTS.matcher(value).matches();
    }

    /**
     * The value of a {@code NAME=} line: taken as written, unless it is plainly code (a call, {@code cfg.password},
     * or a variable followed by a comma or semicolon).
     */
    private static boolean givenOnItsOwnLine(String value) {
        String core = value.replaceFirst("[,;!?]++$", "");
        boolean listed = value.endsWith(",") || value.endsWith(";");
        return !ALGORITHM.matcher(core).matches() && !CODE_CALL.matcher(core).matches()
                && !(CODE_REFERENCE.matcher(core).matches() && KEY_WORD.matcher(core).find())
                && !(listed && VARIABLE.matcher(core).matches());
    }

    /** What the check calls this kind of secret, in plain words. */
    public static String label(String kind) {
        return LABELS.getOrDefault(kind, "Secret value");
    }

    /** The note a blanked-out value becomes, e.g. {@code [OpenAI API key removed]}; never found again. */
    public static String replacement(String kind) {
        return switch (kind) {
            case "password", "connection-password" -> "[password removed]";
            case "secret" -> "[secret removed]";
            case "basic-auth" -> "[login removed]";
            default -> "[" + label(kind) + " removed]";
        };
    }

    /**
     * A few characters to tell values apart, never the value: the first 4 and last 4 of a long one, the first 2 of a
     * short one, nothing of one under 8 characters. A private key shows its type.
     */
    public static String hint(String kind, String value) {
        if (kind.equals("private-key")) {
            Matcher m = PRIVATE_KEY_HEADER.matcher(value);
            String type = m.lookingAt() ? m.group(1).trim() : "";
            return type.isEmpty() ? "Private key" : type + " private key";
        }
        int length = value.codePointCount(0, value.length());
        if (length >= 16) {
            return firstCodePoints(value, 4) + "…" + lastCodePoints(value, 4);
        }
        return length >= 8 ? firstCodePoints(value, 2) + "…" : "…";
    }

    private static String firstCodePoints(String s, int n) {
        return s.substring(0, s.offsetByCodePoints(0, n));
    }

    private static String lastCodePoints(String s, int n) {
        return s.substring(s.offsetByCodePoints(s.length(), -n));
    }

    /** SHA-256 of the value, to remember "not a secret" without keeping the value. */
    public static String fingerprint(String value) {
        return Text.sha256(value);
    }

    /** The text around {@code f} on its line (at most {@link #AROUND} code units a side), other secrets masked. */
    public static Around around(String text, List<Finding> all, Finding f) {
        int lineStart = f.start() == 0 ? 0 : text.lastIndexOf('\n', f.start() - 1) + 1;
        int from = Math.max(lineStart, f.start() - AROUND);
        if (from > lineStart && Character.isLowSurrogate(text.charAt(from))) {
            from++;
        }
        int lineEnd = text.indexOf('\n', f.end());
        if (lineEnd < 0) {
            lineEnd = text.length();
        }
        int to = Math.min(lineEnd, f.end() + AROUND);
        if (to < lineEnd && Character.isLowSurrogate(text.charAt(to))) {
            to--;
        }
        String before = (from > lineStart ? "…" : "") + masked(text, all, f, from, f.start());
        String after = masked(text, all, f, f.end(), to);
        if (to == lineEnd && after.endsWith("\r")) {
            after = after.substring(0, after.length() - 1);
        }
        return new Around(before, to < lineEnd ? after + "…" : after);
    }

    /** {@code text} from {@code from} to {@code to} with every finding in it masked. */
    static String masked(String text, List<Finding> all, int from, int to) {
        return masked(text, all, null, from, to);
    }

    private static String masked(String text, List<Finding> all, Finding self, int from, int to) {
        StringBuilder b = new StringBuilder();
        int at = from;
        for (Finding g : all) {
            if (g.equals(self) || g.end() <= at || g.start() >= to) {
                continue;
            }
            b.append(text, at, Math.max(at, g.start()));
            b.append(MASK);
            at = Math.min(g.end(), to);
        }
        if (at < to) {
            b.append(text, at, to);
        }
        return b.toString();
    }

    /**
     * Keys as a title taken from a text holds them, without *, _ and backticks ({@link Text#deriveTitle}), for a title
     * whose text no longer holds the key. A digit is asked for, so that no long name in code is taken for one.
     */
    private static final List<Rule> UNMARKED = List.of(
            rule("github-token", "\\b(?:gh[pousr](?=[A-Za-z0-9]*\\d)[A-Za-z0-9]{36,255}+"
                    + "|githubpat(?=[A-Za-z0-9]*\\d)[A-Za-z0-9]{50,255}+)(?![A-Za-z0-9])", 0),
            rule("promptbackup-token", "\\bpbk(?=[A-Za-z0-9-]*\\d)[A-Za-z0-9-]{30,60}+(?![A-Za-z0-9-])", 0),
            rule("stripe-key", "\\b(?:sk|rk)live(?=[A-Za-z0-9]*\\d)[A-Za-z0-9]{16,200}+(?![A-Za-z0-9])", 0),
            rule("huggingface-token", "\\bhf(?=[A-Za-z0-9]*\\d)[A-Za-z0-9]{30,100}+(?![A-Za-z0-9])", 0),
            rule("npm-token", "\\bnpm(?=[A-Za-z0-9]*\\d)[A-Za-z0-9]{36}(?![A-Za-z0-9])", 0),
            rule("google-api-key", "\\bAIza(?=[A-Za-z0-9-]*\\d)[A-Za-z0-9-]{28,35}+(?![A-Za-z0-9-])", 0),
            rule("gitlab-token", "\\bglpat-(?=[A-Za-z0-9-]*\\d)[A-Za-z0-9-]{14,64}+(?![A-Za-z0-9-])", 0),
            rule("sendgrid-key", "\\bSG\\.[A-Za-z0-9-]{16,22}+\\.[A-Za-z0-9-]{30,43}+(?![A-Za-z0-9-])", 0));

    /** What is left of a key or password at the end of a title that was cut in the middle of it. */
    private static final List<Rule> CUT_OFF = List.of(
            rule("api-key", "\\b(?:gh[pousr]_?|github_?pat_?|pbk_?|(?:sk|rk)_?live_?|hf_?|npm_?|glpat-|sk-|AIza"
                    + "|xox[abposr]-|SG\\.|eyJ|AKIA|ASIA|ABIA|ACCA)(?=[A-Za-z_.-]*+\\d)[A-Za-z0-9_.-]{4,}+(?=…?$)", 0),
            rule("password|secret", "(?i)" + KEY_NAME + "\\d*[\"']?[ \\t]*(?::=|=>|=|:)[ \\t]*[\"']?"
                    + "([^\\s\"'`#\\[…][^\\s\"'`\\[…]{2,199}+)(?=…?$)", 2),
            rule("connection-password", "(?i)://[^\\s:/@'\"<>]{1,100}+:(?!\\d*+…?$)([^\\s@/'\"<>\\[…]{3,200}+)(?=…?$)",
                    1));

    /** The least of a value left by a cut that is blanked; the app's own hint shows as much of a short value. */
    private static final int SHOWN_PREFIX = 3;

    /**
     * The keys and passwords in these texts, each with the note it becomes. Reads all of them, however long; a null
     * text holds none.
     */
    public static Map<String, String> found(String... texts) {
        Map<String, String> found = new TreeMap<>(Comparator.comparingInt(String::length).reversed()
                .thenComparing(Comparator.naturalOrder())); // longest first: one value may stand inside another
        for (String text : texts) {
            if (text != null) {
                scan(text).forEach(f -> found.putIfAbsent(text.substring(f.start(), f.end()), replacement(f.kind())));
            }
        }
        return found;
    }

    /** The most values looked for all over a text, as each takes one more pass over it. */
    private static final int COPIED_MAX = 300;

    /**
     * Whether a value found in one place is blanked wherever else it stands too. An ordinary word is not, such as the
     * password of {@code postgres://postgres:postgres@db}: every "postgres" said about it would go.
     */
    public static boolean distinctive(String value) {
        return value.length() >= 16 || digitOrSymbol(value);
    }

    /**
     * As {@link #redact(String)}, and copies of the {@link #distinctive} values found elsewhere are blanked with it,
     * where they are not part of a longer word. Of more than {@value #COPIED_MAX} such values, only the first (from
     * {@link #found}, the longest) are looked for.
     */
    public static String redact(String text, Map<String, String> found) {
        String clean = redact(text);
        return clean == null ? null : copies(clean, found, COPIED_MAX, UnaryOperator.identity());
    }

    /** The first {@code most} distinctive values replaced in the text, each written as {@code form} makes it. */
    private static String copies(String text, Map<String, String> found, long most, UnaryOperator<String> form) {
        for (var value : found.entrySet().stream().filter(v -> distinctive(v.getKey())).limit(most).toList()) {
            String written = form.apply(value.getKey());
            if (!written.isEmpty()) {
                text = replaceWhole(text, written, value.getValue());
            }
        }
        return text;
    }

    /** {@code value} replaced by {@code note} wherever it is not cut out of a longer word. */
    private static String replaceWhole(String text, String value, String note) {
        int at = text.indexOf(value);
        if (at < 0) {
            return text;
        }
        StringBuilder clean = new StringBuilder(text.length());
        int kept = 0;
        while (at >= 0) {
            int end = at + value.length();
            if (midWord(text, at) || midWord(text, end)) {
                at = text.indexOf(value, at + 1);
            } else {
                clean.append(text, kept, at).append(note);
                kept = end;
                at = text.indexOf(value, end);
            }
        }
        return clean.append(text, kept, text.length()).toString();
    }

    /**
     * Whether {@code at} is inside a word: an ASCII letter or digit on both sides. Other scripts are written without
     * spaces, and the n, r or t of a {@code \n} written out in a string is not a letter of a word.
     */
    private static boolean midWord(String text, int at) {
        return at > 0 && at < text.length() && asciiLetterOrDigit(text.charAt(at - 1))
                && asciiLetterOrDigit(text.charAt(at))
                && !(at > 1 && text.charAt(at - 2) == '\\' && "nrt".indexOf(text.charAt(at - 1)) >= 0);
    }

    private static boolean asciiLetterOrDigit(char c) {
        return c < 128 && Character.isLetterOrDigit(c);
    }

    /**
     * A title blanked. It is often taken from a text, without *, _ and backticks and cut to fit, so a key can stand in
     * it changed, or in part, where the rules for whole keys do not find it.
     *
     * @param found what was found in the texts the title may have been taken from
     * @param cut   whether the title was cut to fit
     */
    public static String redactTitle(String title, Map<String, String> found, boolean cut) {
        String clean = redact(title);
        if (clean == null) {
            return null;
        }
        // a title is short, so every distinctive value is looked for in it: as it is, and as a title holds it
        clean = copies(clean, found, Long.MAX_VALUE, UnaryOperator.identity());
        clean = copies(clean, found, Long.MAX_VALUE, Secrets::unmarked);
        clean = blank(clean, UNMARKED);
        return cut ? blank(cutValue(clean, found), CUT_OFF) : clean;
    }

    private static String unmarked(String value) {
        return value.replace("*", "").replace("_", "").replace("`", "");
    }

    /** The beginning of a value found, where the title was cut in the middle of it. */
    private static String cutValue(String title, Map<String, String> found) {
        int end = title.endsWith("…") ? title.length() - 1 : title.length();
        int longest = SHOWN_PREFIX - 1;
        String note = null;
        for (var value : found.entrySet()) {
            if (!distinctive(value.getKey())) {
                continue;
            }
            for (String form : new String[] {value.getKey(), unmarked(value.getKey())}) {
                for (int n = Math.min(form.length() - 1, end); n > longest; n--) {
                    if (title.regionMatches(end - n, form, 0, n) && !midWord(title, end - n)) {
                        longest = n;
                        note = value.getValue();
                    }
                }
            }
        }
        return note == null ? title : title.substring(0, end - longest) + note + title.substring(end);
    }

    private static String blank(String text, List<Rule> rules) {
        for (Rule rule : rules) {
            Matcher m = rule.pattern().matcher(text);
            StringBuilder clean = new StringBuilder();
            int at = 0;
            while (m.find()) {
                String kind = rule.kind().equals("password|secret") ? typed(m.group(1)) : rule.kind();
                clean.append(text, at, m.start(rule.group())).append(replacement(kind));
                at = m.end(rule.group());
            }
            text = clean.append(text, at, text.length()).toString();
        }
        return text;
    }

    /** Whether a key's name, such as {@code DB_PWD} or {@code client_secret}, names a password or another secret. */
    private static String typed(String name) {
        return name.toLowerCase(Locale.ROOT).matches(".*(pass|pw).*") ? "password" : "secret";
    }

    /**
     * The text with each key or password replaced by its note. Reads all of it, however long: this is what stops a key
     * leaving this PC (sync) or being stored (the cloud), so nothing past {@link #find}'s limit may slip through.
     */
    public static String redact(String text) {
        List<Finding> found = text == null ? List.of() : scan(text);
        if (found.isEmpty()) {
            return text;
        }
        StringBuilder clean = new StringBuilder(text.length());
        int at = 0;
        for (Finding f : found) {
            clean.append(text, at, f.start()).append(replacement(f.kind()));
            at = f.end();
        }
        return clean.append(text, at, text.length()).toString();
    }
}
