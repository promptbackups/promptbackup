package com.kvn.promptstore.secret;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import com.kvn.promptstore.support.Batches;
import com.kvn.promptstore.support.Text;

/**
 * Keys and passwords pasted into a chat: what the check finds (and exactly where), what it leaves alone (placeholders,
 * documentation examples, its own "removed" notes), and how much of a value it ever shows.
 */
class SecretsTest {

    private static final String MIXED = "q7Lm2Xv9Rt4Kp8Hz3Nw6Bc1Fy5Jd0Gs";
    private static final String UPPER = "Q7LM2XV9RT4KP8HZ3NW6BC1FY5JD0GS";
    private static final String HEX = "3f9a0c7e1b5d8246";

    /**
     * A made-up value of the given length from {@code pool}: the same characters every run and never a real key, so
     * this file holds nothing that looks like a leaked key to a scanner.
     */
    static String made(String pool, int length) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; b.length() < length; i++) {
            b.append(pool.charAt((i * 7 + 3) % pool.length()));
        }
        return b.toString();
    }

    static String made(int length) {
        return made(MIXED, length);
    }

    private static String privateKey() {
        StringBuilder b = new StringBuilder("-----BEGIN RSA PRIVATE KEY-----\n");
        for (int i = 0; i < 5; i++) {
            b.append(made(64)).append('\n');
        }
        return b.append("-----END RSA PRIVATE KEY-----").toString();
    }

    /** kind, a text, the value in it that must be found. */
    static Stream<Arguments> secrets() {
        String aws = "AKIA" + made(UPPER, 16);
        String awsSecret = made(40);
        String github = "ghp_" + made(36);
        String githubPat = "github_pat_" + made(82);
        String gitlab = "glpat-" + made(20);
        String anthropic = "sk-ant-api03-" + made(93);
        String openai = "sk-proj-" + made(100);
        String google = "AIza" + made(35);
        String slack = "xoxb-1234567890-" + made(24);
        String webhook = "https://hooks.slack.com/services/T" + made(UPPER, 8) + "/B" + made(UPPER, 10) + "/" + made(24);
        String stripe = "sk_live_" + made(24);
        String hugging = "hf_" + made(34);
        String npm = "npm_" + made(36);
        String sendgrid = "SG." + made(22) + "." + made(43);
        String jwt = "eyJ" + made(20) + ".eyJ" + made(30) + "." + made(43);
        String bearer = made(40);
        String basic = made(24) + "==";
        String azure = made(86) + "==";
        String generic = "sk-" + made(HEX, 32);
        String dbPassword = "Tr0ub4dor-" + made(8);
        String jdbcPassword = made(12);
        String envPassword = "Qz7" + made(9);
        String yamlPassword = made(12);
        String jsonSecret = made(24);
        String envToken = made(20);
        String key = privateKey();
        return Stream.of(
                Arguments.of("aws-access-key", "aws configure set aws_access_key_id " + aws, aws),
                Arguments.of("aws-secret-key", "aws_secret_access_key = " + awsSecret, awsSecret),
                Arguments.of("github-token", "git clone https://" + github + "@github.com/me/app.git", github),
                Arguments.of("github-token", "token: " + githubPat, githubPat),
                Arguments.of("gitlab-token", "use " + gitlab + " for the registry", gitlab),
                Arguments.of("anthropic-key", "export ANTHROPIC_API_KEY=" + anthropic, anthropic),
                Arguments.of("openai-key", "OPENAI_API_KEY=\"" + openai + "\"", openai),
                Arguments.of("google-api-key", "maps?key=" + google + "&q=x", google),
                Arguments.of("slack-token", "SLACK_BOT=" + slack, slack),
                Arguments.of("slack-webhook", "curl -X POST " + webhook + " -d '{}'", webhook),
                Arguments.of("stripe-key", "Stripe.apiKey = \"" + stripe + "\";", stripe),
                Arguments.of("huggingface-token", "login(" + hugging + ")", hugging),
                Arguments.of("npm-token", "//registry.npmjs.org/:_authToken=" + npm, npm),
                Arguments.of("sendgrid-key", "key " + sendgrid, sendgrid),
                Arguments.of("jwt", "cookie session=" + jwt + "; Path=/", jwt),
                Arguments.of("bearer-token", "curl -H \"Authorization: Bearer " + bearer + "\" https://api.internal/v1", bearer),
                Arguments.of("basic-auth", "Authorization: Basic " + basic, basic),
                Arguments.of("azure-key", "DefaultEndpointsProtocol=https;AccountName=acct;AccountKey=" + azure
                        + ";EndpointSuffix=core.windows.net", azure),
                Arguments.of("private-key", "My key:\n" + key + "\nthanks", key),
                Arguments.of("api-key", "Send the key " + generic + " in the header", generic),
                Arguments.of("connection-password", "DATABASE_URL=postgres://app:" + dbPassword + "@db.internal:5432/app",
                        dbPassword),
                Arguments.of("connection-password", "jdbc:postgresql://db:5432/app?user=app&password=" + jdbcPassword,
                        jdbcPassword),
                Arguments.of("password", "MYSQL_ROOT_PASSWORD=" + envPassword, envPassword),
                Arguments.of("password", "db:\n  password: " + yamlPassword + "\n  port: 5432", yamlPassword),
                Arguments.of("secret", "{\"client_secret\": \"" + jsonSecret + "\"}", jsonSecret),
                Arguments.of("secret", "GITHUB_TOKEN=" + envToken, envToken));
    }

    /** The same for command lines, escaped quotes and sentences: kind, a text, the value in it. */
    static Stream<Arguments> commandLinesAndSentences() {
        String password = "Zx9k" + made(8);
        String hashed = "Zx9k#" + made(7);
        String token = made(24);
        return Stream.of(
                Arguments.of("password", "PGPASSWORD=" + password + " psql -h db -U app", password),
                Arguments.of("password", "docker run -e POSTGRES_PASSWORD=" + password + " -d postgres:17", password),
                Arguments.of("password", "docker run --env MYSQL_ROOT_PASSWORD=" + password + " mysql", password),
                Arguments.of("password", "    - POSTGRES_PASSWORD=" + password, password),
                Arguments.of("password", "run PGPASSWORD=" + password + ", then retry", password),
                Arguments.of("password", "tool --password=" + password + " --verbose", password),
                Arguments.of("secret", "deploy --api-token=" + token + " --prod", token),
                Arguments.of("password", "DB_PASSWORD=" + hashed, hashed),
                Arguments.of("password", "export DB_PASSWORD=" + hashed + " # the app's login", hashed),
                Arguments.of("password", "connect(\"host=db password=\\\"" + password + "\\\"\")", password),
                Arguments.of("secret", "\"body\": \"{\\\"client_secret\\\": \\\"" + token + "\\\"}\"", token),
                Arguments.of("password", "my password is " + password + ", can you check it?", password),
                Arguments.of("password", "My database password is: **" + password + "**.", password),
                Arguments.of("password", "my wifi password is `" + password + "`", password),
                Arguments.of("password", "my password is Welcome1!", "Welcome1!"),
                Arguments.of("password", "so my password is hunter2024.", "hunter2024"));
    }

    /** Passwords given mid-sentence, after a command's flag or in a connection string: kind, a text, the value. */
    static Stream<Arguments> midTextAndFlags() {
        String v = "Zx9k" + made(8);
        String marked = "Zx9k&" + made(4) + " " + made(5);
        return Stream.of(
                // as the tester wrote them
                Arguments.of("password", "the db password=" + v + " fails", v),
                Arguments.of("password", "host=db user=app password=" + v + " dbname=app", v),
                Arguments.of("password", "I set password = " + v, v),
                Arguments.of("password", "the password is " + v, v),
                Arguments.of("secret", "the call sends api_key=" + v + " in the query", v),
                Arguments.of("password", "curl -u admin:" + v + " https://db.internal:9200", v),
                Arguments.of("password", "mysql -p" + v, v),
                Arguments.of("password", "login: admin / password: " + v, v),
                // related forms
                Arguments.of("password", "the pw: " + v + " (old one)", v),
                Arguments.of("password", "connect with pw=" + v + ", then retry", v),
                Arguments.of("password", "set db_pw = " + v, v),
                Arguments.of("password", "the pwd is " + v + ".", v),
                Arguments.of("password", "The root password is: **" + v + "**", v),
                Arguments.of("password", "DB_PASSWORD is " + v + ", change it", v),
                Arguments.of("password", "is password=" + v + "?", v),
                Arguments.of("password", "- password: " + v, v),
                Arguments.of("password", "**Password:** " + v, v),
                Arguments.of("password", "Password : `" + v + "`", v),
                Arguments.of("password", "user=admin, password: " + v + ", host=db", v),
                Arguments.of("secret", "here is the API key: " + v + " for staging", v),
                Arguments.of("secret", "with client_secret: " + v + " in the form", v),
                Arguments.of("secret", "then token=" + v + " expires", v),
                Arguments.of("password", "spring.datasource.password=" + v + " is set", v),
                // "monkey" holds "key", but is no key's name
                Arguments.of("password", "the db password=monkey123 fails", "monkey123"),
                // command lines
                Arguments.of("password", "curl -su admin:" + v + " localhost", v),
                Arguments.of("password", "curl --user admin:" + v + " localhost", v),
                Arguments.of("password", "curl --user=admin:" + v + " localhost", v),
                Arguments.of("password", "curl -uadmin:" + v + " localhost", v),
                Arguments.of("password", "curl -u \"admin@corp.test:" + marked + "\" localhost", marked),
                Arguments.of("password", "curl -u 'admin:" + marked + "' localhost", marked),
                Arguments.of("password", "curl -u admin:\"" + marked + "\" localhost", marked),
                Arguments.of("password", "curl -X POST https://api.internal \\\n  -H 'Accept: a/b' \\\n  -u admin:" + v, v),
                Arguments.of("password", "mysql -h db -u root -p" + v + " appdb", v),
                Arguments.of("password", "mysqldump -uroot -p'" + marked + "' shop > dump.sql", marked),
                Arguments.of("password", "docker exec -it db mariadb -uroot -p\"" + v + "\"", v),
                Arguments.of("password", "net use Z: \\\\files\\share " + v + " /user:corp\\alice", v),
                Arguments.of("password", "net use \\\\files\\share \"" + marked + "\" /user:alice", marked),
                Arguments.of("password", "net use Z: \\\\files\\share /user:corp\\alice " + v + " /persistent:yes", v),
                // a ; in quotes ends no command
                Arguments.of("password",
                        "curl -H \"Content-Type: application/json; charset=utf-8\" -u admin:" + v + " localhost", v),
                // passwords that only look a little like a tag, a variable or a path
                Arguments.of("password", "set password=!Summer2024x now", "!Summer2024x"),
                Arguments.of("password", "the db password=superSecret123 fails", "superSecret123"),
                Arguments.of("password", "the db password=Sunny.Turkey42 fails", "Sunny.Turkey42"),
                Arguments.of("password", "the db password=aB3[xY9#qP] fails", "aB3[xY9#qP]"),
                Arguments.of("password", "set password=mySecret99 and retry", "mySecret99"),
                Arguments.of("password", "set password=summerSun24 and retry", "summerSun24"),
                Arguments.of("password", "the db password=adminPass123 fails", "adminPass123"));
    }

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource({"secrets", "commandLinesAndSentences", "midTextAndFlags"})
    void findsTheValueExactlyWhereItIs(String kind, String text, String value) {
        List<Secrets.Finding> found = Secrets.find(text);
        assertThat(found).hasSize(1);
        Secrets.Finding f = found.getFirst();
        assertThat(f.kind()).isEqualTo(kind);
        assertThat(text.substring(f.start(), f.end())).isEqualTo(value);
    }

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource({"secrets", "commandLinesAndSentences", "midTextAndFlags"})
    void itsOwnRemovedNoteIsNeverFoundAgain(String kind, String text, String value) {
        String blanked = text.replace(value, Secrets.replacement(kind));
        assertThat(Secrets.find(blanked)).isEmpty();
        assertThat(Secrets.replacement(kind)).startsWith("[").endsWith(" removed]");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "OPENAI_API_KEY=sk-proj-xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx",
            "OPENAI_API_KEY=your-api-key-here",
            "OPENAI_API_KEY=sk-...",
            "DB_PASSWORD=${DB_PASSWORD}",
            "DB_PASSWORD=$(cat /run/secrets/db)",
            "password: <your password>",
            "api_key = \"YOUR_API_KEY\"",
            "AWS key AKIAIOSFODNN7EXAMPLE",
            "aws_secret_access_key = wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY",
            "postgres://user:password@localhost:5432/db",
            "postgres://app:${PGPASSWORD}@db/app",
            "mongodb://admin:<password>@cluster0.mongodb.net",
            "TOKENIZER=cl100k_base",
            "MAX_TOKENS=100000000",
            "PASSWORD_RESET_URL=https://app.internal/reset",
            "PWD=/home/me/projects/app",
            "token = \"Bearer \" + jwt",
            "password = os.environ[\"DB_PASSWORD\"]",
            "\"password\": \"required\"",
            "api_key = \"string\"",
            "SECRET_KEY=aaaaaaaaaaaaaaaaaaaaaaaa",
            "Authorization: Bearer $TOKEN",
            "Authorization: Bearer <token>",
            "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxMjM0NTY3ODkwIiwibmFtZSI6IkpvaG4gRG9lIiwiaWF0IjoxNTE2MjM5MDIyfQ"
                    + ".SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c",
            "-----BEGIN PRIVATE KEY-----\nMIIEvQIBADANBgkqhkiG9w0BAQEFAASC...\n-----END PRIVATE KEY-----",
            "pip install scikit-learn  # sk-learn",
            "the task-sk-12 is done",
            "DB_PASSWORD=[password removed]",
            "No secrets here, only words and code: `let total = items.length;`",
            // command lines in documentation and scripts
            "PGPASSWORD=<your password> psql -h db",
            "PGPASSWORD=$PGPASS psql -h db",
            "PGPASSWORD=\"$PGPASS\" psql -h db",
            "PGPASSWORD=${DB_PASSWORD} psql -h db",
            "PGPASSWORD=$(cat ~/.pgpass) psql -h db",
            "PGPASSWORD=%PGPASS% psql -h db",
            "PGPASSWORD=**** psql -h db",
            "PGPASSWORD=changeme123 psql -h db",
            "PGPASSWORD=yourpassword123 psql -h db",
            "docker run -e POSTGRES_PASSWORD=mysecretpassword -d postgres",
            "docker run -e MYSQL_ROOT_PASSWORD=my-secret-pw -d mysql",
            "docker run -e POSTGRES_PASSWORD=$DB_PASSWORD postgres",
            "docker run -e POSTGRES_PASSWORD postgres",
            "docker run -e POSTGRES_PASSWORD_FILE=/run/secrets/db-password-v2 postgres",
            "tool --password=<your password>",
            "tool --password=$DB_PASS",
            "tool --password=${DB_PASS}",
            "tool --password=********",
            "tool --password=changeme",
            "tool --password=the-db-password",
            "docker login --password-stdin",
            // code that names where a secret is, not the secret
            "const API_TOKEN=config.apiToken;",
            "AUTH_TOKEN=response.headers.authorization next",
            "DB_PASSWORD=getPassword(); // from the vault",
            "call it with password=\\\"<your password>\\\"",
            "call it with password=\\\"${DB_PASSWORD}\\\"",
            "{\\\"password\\\": \\\"required\\\"}",
            "DB_PASSWORD: #set-this-in-the-vault",
            // sentences that say something about a password without giving it
            "my password is <your password>",
            "my password is $DB_PASS",
            "my password is ${X}",
            "my password is ********",
            "my password is changeme",
            "my password is incorrect!",
            "my password is not working",
            "my password is expired, how do I reset it?",
            "my password is case-sensitive",
            "my password is base64-encoded",
            "my password is SHA-256-hashed.",
            "my password is AES256-encrypted",
            "my password is stored in 1Password",
            "my password is DB_PASSWORD_2",
            "my password is user@example.org",
            "my password is 12345678",
            "my password is [password removed]",
            "the password is wrong, and my password reset is broken",
            // code that compares a secret or reaches for it
            "if (PASSWORD==inputPassword1)",
            "PASSWORD==inputPassword1",
            "const API_TOKEN=user?.apiToken;",
            "  token: session?.user?.token2,"})
    void leavesPlaceholdersExamplesAndOrdinaryTextAlone(String text) {
        assertThat(Secrets.find(text)).isEmpty();
    }

    /** Sentences and code that name a password without giving one, in the forms the mid-text rules read. */
    @ParameterizedTest
    @ValueSource(strings = {
            // "the password is ..."
            "the password is wrong",
            "the password is required",
            "the password is incorrect, please try again",
            "the password is case-sensitive",
            "the password is SHA-256 hashed",
            "the password is base64encoded",
            "the password is bcrypt-hashed",
            "the password is 8-16 characters long",
            "the password is at least 12 characters",
            "the password is stored in 1Password",
            "the password is 1Password",
            "the password is <password>",
            "the password is $DB_PASSWORD",
            "the password is ${{ secrets.X }}",
            "the password is config.dbPassword2",
            "the password is SHA256(salt+input)",
            "the password is process.env.DB_PASSWORD",
            "the pw is ${DB_PW}",
            "my password is Argon2id",
            // "password: ..."
            "password: required",
            "Password: at least 8 characters, 1 number",
            "  password: ${{ secrets.X }}",
            "with:\n  username: ci\n  password: ${{ secrets.REGISTRY_TOKEN2 }}",
            "password: <password>",
            "password: {{ db_password_2 }}",
            "password: /run/secrets/db_password_2",
            "- password: #set-in-the-vault-2",
            "interface Login { password: string; }",
            "password: z.string().min(8),",
            "password: req.body.password2,",
            "return { username, password: hashedPassword1 };",
            "connect({host, password: newPassword123, port: 5432});",
            "{user:user1,password:newPassword123,retries:3}",
            "Password: cfg.Password2,",
            "Password: os.Getenv(\"DB_PASSWORD\"),",
            "password: passwordField.text!",
            "val password: CharArray? = null",
            "password: VARCHAR2(255) NOT NULL",
            "column password: varchar255",
            "password: sha256hash of the input",
            "apiKey: apiKey2,",
            "input.password:nth-child(2) {",
            "Access denied for user 'root' (using password: YES)",
            "SyntaxError: Unexpected token: identifier2",
            "Password: ••••••••••",
            "password: [hidden]",
            "vault password: 1Password",
            // tags, parameters of a query, how a password is kept, and where it is kept
            "the field password: !include_file",
            "where password=:password1 and name=:name",
            "update users set password = :new_password",
            "update users set password = ?1::text",
            "the password is hashed+salted",
            "password: hashed+salted",
            "the password is secrets/db2/password-v2",
            "with password=secrets/db-password-v2 in vault",
            "Password: GetPassword(),",
            "  password: getPassword(),",
            "password = Column(String(128))",
            "  password: DataTypes.STRING,",
            "  password: passwordSchema,",
            "token = tokens[index+1]",
            "mysql -prompt=db1 shop",
            // "password=..." and "password = ..."
            "password=$DB_PASSWORD",
            "connect with password=$DB_PASSWORD and retry",
            "set password = ${DB_PASSWORD} first",
            "set password = <password>",
            "I set password = the one from the vault",
            "db.connect(user=user, password=password2)",
            "f(password=password2,user=user1)",
            "form.save(password1=password2)",
            "connect({host, password: userPass2 })",
            "f(password=adminPwd2)",
            "f(password=testPassword1)",
            "f(password=rootPassword2)",
            "self.password = kwargs.get('password')",
            "password = request.form['password']",
            "password = sys.argv[1]",
            "secret = secrets.token_hex(32)",
            "api_key = settings.API_KEY_V2",
            "client = Client(api_key=config.apiKey2)",
            "password=%s dbname=app",
            "password={password} dbname=app",
            "if password == password2:",
            "if (password != confirmPassword2) {",
            "the next call adds &pageToken=CiAKGjBpNDd2Nmp2 to it",
            "and next_page_token=CiAKGjBpNDd2Nmp2 comes back",
            "GET /orders?$skiptoken=CiAKGjBpNDd2Nmp2",
            // curl
            "curl -u $USER:$PASS https://db.internal",
            "curl -u \"$USER:$PASS\" https://db.internal",
            "curl -u <user>:<password> https://db.internal",
            "curl -u user:password https://db.internal",
            "curl -u admin https://db.internal",
            "curl -u admin:${ADMIN_PASSWORD} https://db.internal",
            "curl -u \"elastic:$ELASTIC_PASSWORD\" localhost:9200",
            "curl -u admin:%ADMIN_PASS% https://db.internal",
            "curl --user-agent Mozilla/5.0 http://db.internal:8080/a1",
            "curl -s https://get.internal/x | sudo -u app:staff2 sh",
            "docker run -u 1000:1000 alpine",
            "docker run --user node:node22 alpine",
            "curl -s https://get.internal/x; sudo -u app:staff2abc sh",
            "curl -s https://get.internal/x && sudo -u app:staff2abc sh",
            "curl -s https://get.internal/x \\\n  | sh; ssh-keygen -u app:staff2abc",
            // mysql: a long option written with one dash
            "mysql -port=3306 shop",
            "mysql -protocol=tcp4 shop",
            "mysqld_safe; mysql -pid-file=/run/m1.pid",
            "mysql shop; grep -pattern=ab12 log",
            // mysql
            "mysql -p dbname",
            "mysql -u root -p",
            "mysql -u root -p shop_2024",
            "mysql -P3306 -h db",
            "mysql -p\"$MYSQL_PWD\" shop",
            "mysql -p$DB_PASS shop",
            "mysql -p<password> shop",
            "mysql -pPASSWORD shop",
            "mysql -pyourpassword1 shop",
            "mysqldump --protocol=tcp --port=3306 shop",
            "docker run --name mysql -p3306:3306 -d mysql:8",
            "docker run --name mysql -p127.0.0.1:3306:3306/tcp -d mysql:8",
            "docker exec db mkdir -p/var/lib/app2",
            // net use
            "net use \\\\files\\share /user:corp\\alice",
            "net use Z: \\\\files\\share2 /persistent:yes /user:alice1",
            "net use \\\\files\\share * /user:alice",
            "net use \\\\files\\share %PASS% /user:alice",
            "net use \\\\files\\share <password> /user:<name>",
            "net use \"\\\\files\\My Reports2024\" /user:alice",
            "net use Z: \\\\files\\share /user:alice /persistent:no",
            "net use Z: \\\\files\\share /user:alice \\\\other\\share2",
            "net use Z: /delete"})
    void leavesSentencesAndCodeThatNameAPasswordAlone(String text) {
        assertThat(Secrets.find(text)).isEmpty();
    }

    /** What the detector found before the mid-line rules came, and must go on finding: a text, the value in it. */
    static Stream<Arguments> foundBefore() {
        return Stream.of(
                // not references, though a part of them holds "key", "pass" or "secret"
                Arguments.of("DB_PASSWORD=super.secret99", "super.secret99"),
                Arguments.of("password: summer.monkey7", "summer.monkey7"),
                Arguments.of("password=Sunny.Turkey42", "Sunny.Turkey42"),
                Arguments.of("DB_PASSWORD=john.pass2024x", "john.pass2024x"),
                Arguments.of("SECRET_KEY=django.insecure.key2", "django.insecure.key2"),
                Arguments.of("DB_PASSWORD=key.lime.pie9", "key.lime.pie9"),
                Arguments.of("DB_PASSWORD=data.pipeline7", "data.pipeline7"),
                Arguments.of("password: form.filler22", "form.filler22"),
                Arguments.of("password=values.first1", "values.first1"),
                // not variables: the line's comma or semicolon stays with them, as before
                Arguments.of("password=summerSun24;", "summerSun24;"),
                Arguments.of("Password=mySecret99;", "mySecret99;"),
                Arguments.of("password: letMeIn99,", "letMeIn99,"),
                Arguments.of("password=secretSquirrel1,", "secretSquirrel1,"),
                // not calls or indexes
                Arguments.of("DB_PASSWORD=Qx7(kL9mP2)", "Qx7(kL9mP2)"),
                Arguments.of("password: Summer(2024)", "Summer(2024)"),
                Arguments.of("password=A1b2C3d4(e5)", "A1b2C3d4(e5)"),
                Arguments.of("DB_PASSWORD=aB3[xY9#qP]", "aB3[xY9#qP]"),
                // not an algorithm's name, nor the 1Password app
                Arguments.of("api_token=base64abcdefghij", "base64abcdefghij"),
                Arguments.of("token: bcrypt-is-my-passphrase", "bcrypt-is-my-passphrase"),
                Arguments.of("PASSWORD=1Password", "1Password"),
                Arguments.of("postgres://app:1Password@db:5432/x", "1Password"),
                Arguments.of("my password is sha256abc!", "sha256abc!"));
    }

    /**
     * A {@code NAME=} or {@code NAME:} line of its own holds nothing but the value: it is taken whole, whatever its
     * characters, as before. A text, the value in it.
     */
    static Stream<Arguments> onALineOfItsOwn() {
        String v = "Zx9kAbc123";
        return Stream.of(
                Arguments.of("DB_PASSWORD=Abc12345—xyz99", "Abc12345—xyz99"),
                Arguments.of("DB_PASSWORD=Abc12345–xyz99 # prod", "Abc12345–xyz99"),
                Arguments.of("export API_KEY=Abc12345密码xyz", "Abc12345密码xyz"),
                Arguments.of("password: " + v + "然后连接数据库", v + "然后连接数据库"),
                Arguments.of("password=" + v + "\u3000次に", v + "\u3000次に"),
                Arguments.of("password: " + v + "\u00a0and\u00a0more", v + "\u00a0and\u00a0more"),
                Arguments.of("  password: “" + v + "”", "“" + v + "”"),
                Arguments.of("DB_PASSWORD=Abc12345‘xyz99", "Abc12345‘xyz99"),
                Arguments.of("DB_HOST=db\r\nDB_PASSWORD=Abc12345—xyz99\r\nDB_PORT=5432", "Abc12345—xyz99"),
                Arguments.of("password=" + v + "，password=Qm4tPw2xLr8", v + "，password=Qm4tPw2xLr8"));
    }

    /**
     * Elsewhere a value can have something right behind it and no space: what a JSON string writes out, spaces and
     * punctuation that are not ASCII, text that is written without spaces. A text, the value in it.
     */
    static Stream<Arguments> followedWithoutASpace() {
        String v = "Zx9kAbc123";
        return Stream.of(
                Arguments.of("{\"content\":\"password: " + v + "\\nhost: db\"}", v),
                Arguments.of("{\"content\":\"the password is " + v + "\\r\\nhost: db\"}", v),
                Arguments.of("{\"content\":\"set password=" + v + "\\thost=db\"}", v),
                Arguments.of("{\"cmd\":\"mysql -p" + v + "\\nls\"}", v),
                Arguments.of("{\"env\":\"DB_PASSWORD=" + v + "\\nDB_HOST=db\"}", v),
                Arguments.of("我的password=" + v + "，然后连接数据库", v),
                Arguments.of("so password: " + v + "然后连接数据库", v),
                Arguments.of("the password is " + v + "—change it soon", v),
                Arguments.of("the password is " + v + "–change it soon", v),
                Arguments.of("so password: " + v + "\u00a0and\u00a0more", v),
                Arguments.of("use password=" + v + "\u3000次に", v),
                Arguments.of("password: “" + v + "” then", v),
                Arguments.of("the password is ‘" + v + "’, then", v),
                Arguments.of("note password: 「" + v + "」です", v),
                Arguments.of("run DB_PASSWORD=Abc12345—xyz99 psql", "Abc12345"),
                Arguments.of("my password is " + v + "—ok", v),
                Arguments.of("tool --password=" + v + "。次", v),
                Arguments.of("run DB_PASSWORD=aB3[xY9#qP] psql", "aB3[xY9#qP]"),
                Arguments.of("run DB_PASSWORD=Qx7{kL9mP2} psql", "Qx7{kL9mP2}"));
    }

    @ParameterizedTest
    @MethodSource({"foundBefore", "onALineOfItsOwn", "followedWithoutASpace"})
    void findsExactlyTheValue(String text, String value) {
        assertThat(Secrets.find(text)).extracting(f -> text.substring(f.start(), f.end())).containsExactly(value);
    }

    /** With no space between them, the search for the next one starts where the value ended. */
    @ParameterizedTest
    @ValueSource(strings = {
            "use password=Zx9kAbc123，password=Qm4tPw2xLr8",
            "{\"env\":\"DB_PASSWORD=Zx9kAbc123\\nAPI_TOKEN=Qm4tPw2xLr8\"}",
            "{\"text\":\"password: Zx9kAbc123\\npassword: Qm4tPw2xLr8\"}"})
    void findsTheNextValueTooThoughNoSpaceSeparatesThem(String text) {
        assertThat(Secrets.find(text)).extracting(f -> text.substring(f.start(), f.end()))
                .containsExactly("Zx9kAbc123", "Qm4tPw2xLr8");
    }

    /** The cut at 120 characters leaves the start of the value, glued to mysql's -p. */
    @Test
    void aPasswordAfterMysqlsFlagCutOffAtTheEndOfATitleIsBlanked() {
        String password = "Zq7kT9mP2xLw4Rv8Ns3";
        String text = "please look at why this fails on the staging box since the upgrade of the server last week: "
                + "mysql -h db -p" + password + " shop";
        String title = Text.deriveTitle(text, "");
        assertThat(title).hasSize(Text.DERIVED_TITLE_MAX).contains("-pZq7").doesNotContain(password);

        assertThat(Secrets.redactTitle(title, Secrets.found(text), true)).doesNotContain("Zq7")
                .endsWith("-p[password removed]…");
        // the text no longer holds it
        assertThat(Secrets.redactTitle(title, Map.of(), true)).doesNotContain("Zq7");
    }

    /** The title taken from such a text holds the value too, also one the title's cut left only part of. */
    @Test
    void aTitleHoldingOneOfTheseFormsIsBlanked() {
        midTextAndFlags().forEach(a -> {
            String text = (String) a.get()[1];
            String value = (String) a.get()[2];
            Map<String, String> found = Secrets.found(text);
            assertThat(Secrets.redactTitle(Text.deriveTitle(text, ""), found, true)).as(text)
                    .doesNotContain(value.substring(0, 6));
        });
    }

    /** Blanking out changes the saved text for good: a copy elsewhere goes only if it can't be ordinary text. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            password            | Kj7#pQ2vXm9a
            password            | welcome1
            password            | Summer2024
            secret              | Summer2024!
            connection-password | correct-horse-battery-staple
            password            | Tr0ub4dor&3
            jwt                 | abcdefgh.ijklmnop1.qrstuvwx
            sendgrid-key        | SG1abcdef.ghijklmnop.qrstuvwxyz
            """)
    void blankingOutTakesTheOtherCopiesOfADistinctiveValue(String kind, String value) {
        assertThat(Secrets.copiedWhenBlankedOut(kind, value)).isTrue();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            password            | a1#x9
            password            | Ab#4xY!
            password            | swordfish
            password            | welcome!
            password            | password!!
            connection-password | abcdefghijklmnop
            password            | getUserPasswordFromStore
            connection-password | 1234567890123456
            password            | base64-encoded
            password            | Python3.12
            password            | input1.value;
            secret              | userService.apiHost2
            """)
    void blankingOutLeavesTheOtherCopiesOfAShortOrWordLikeValue(String kind, String value) {
        assertThat(Secrets.copiedWhenBlankedOut(kind, value)).isFalse();
    }

    /** A password that is an ordinary word is blanked where it is recognised, not wherever that word stands. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            postgres | DATABASE_URL=postgres://postgres:postgres@db:5432/app | image: postgres:17-alpine, postgresql://
            guest    | amqp://guest:guest@localhost:5672                     | The guest user may only connect locally.
            admin    | mysql://admin:admin@127.0.0.1/shop                    | Do not keep admin as the administrator.
            """)
    void anOrdinaryWordFoundAsAPasswordIsNotBlankedElsewhere(String password, String prompt, String response) {
        Map<String, String> found = Secrets.found(prompt, response);
        assertThat(found).containsOnlyKeys(password);

        assertThat(Secrets.redact(prompt, found))
                .isEqualTo(prompt.replace(":" + password + "@", ":[password removed]@"));
        assertThat(Secrets.redact(response, found)).isEqualTo(response);
        assertThat(Secrets.redactTitle(password + " setup", found, false)).isEqualTo(password + " setup");
        String cutTitle = "why does my " + password.substring(0, 4) + "…";
        assertThat(Secrets.redactTitle(cutTitle, found, true)).isEqualTo(cutTitle);
    }

    @ParameterizedTest
    @ValueSource(strings = {"swordfish", "refresh_token", "correct-horse", "abcdefghijklmno"})
    void aValueOfLettersUnderSixteenCharactersIsNotCopied(String password) {
        Map<String, String> found = Secrets.found("amqp://app:" + password + "@db");
        assertThat(found).containsOnlyKeys(password);
        assertThat(Secrets.redact("it is " + password + ".", found)).isEqualTo("it is " + password + ".");
    }

    @ParameterizedTest
    @ValueSource(strings = {"Tr0ubador", "pa#ssword!", "abcdefghijklmnop", "correct-horse-battery"})
    void aValueWithADigitOrASymbolOrSixteenCharactersIsCopied(String password) {
        Map<String, String> found = Secrets.found("amqp://app:" + password + "@db");
        assertThat(found).containsOnlyKeys(password);
        assertThat(Secrets.redact("it is " + password + ".", found)).isEqualTo("it is [password removed].");
    }

    @Test
    void aCopyIsBlankedOnlyWhereItIsNotPartOfALongerWord() {
        String password = "Zq7" + made(9);
        Map<String, String> found = Secrets.found("DB_PASSWORD=" + password);
        assertThat(Secrets.redact("(" + password + "), **" + password + "**, __" + password + "__ " + password, found))
                .isEqualTo("([password removed]), **[password removed]**, __[password removed]__ [password removed]");

        String longerWords = "x" + password + " and " + password + "5";
        assertThat(Secrets.redact(longerWords, found)).isEqualTo(longerWords);
        assertThat(Secrets.redactTitle(longerWords, found, false)).isEqualTo(longerWords);

        // Chinese is written without spaces, and the n of a "\n" written out is not a word's letter
        assertThat(Secrets.redact("密码是" + password + "了 \"user\\n" + password + "\\n\"", found))
                .isEqualTo("密码是[password removed]了 \"user\\n[password removed]\\n\"");
    }

    @Test
    void thousandsOfValuesDoNotMakeBlankingSlow() {
        String longest = "Zq7-the-longest-of-them-all";
        StringBuilder env = new StringBuilder("API_TOKEN=" + longest + "\n");
        for (int i = 0; i < 80_000; i++) {
            env.append("DB_PASSWORD=Zq7x").append(100_000 + i).append('\n');
        }
        String text = env.toString();
        Map<String, String> found = Secrets.found(text);
        assertThat(found).hasSize(80_001);

        String blanked = assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> Secrets.redact(text + "again " + longest, found));

        assertThat(blanked).doesNotContain("Zq7x", longest);
    }

    @Test
    void aFewHundredValuesAreEachBlankedWhereverTheyStand() {
        StringBuilder env = new StringBuilder();
        StringBuilder again = new StringBuilder();
        for (int i = 0; i < 300; i++) {
            env.append("DB_PASSWORD=Zq7x").append(100_000 + i).append('\n');
            again.append("then Zq7x").append(100_000 + i).append('\n');
        }
        assertThat(Secrets.redact(again.toString(), Secrets.found(env.toString()))).doesNotContain("Zq7x");
    }

    @Test
    void aPrivateKeyHeaderOfEndlessWordsDoesNotOverflow() {
        assertThat(Secrets.find("-----BEGIN " + "WORD ".repeat(100_000) + "PRIVATE KEY-----")).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"'', ''", "'EC ', ''", "'OPENSSH ', ''", "'ENCRYPTED ', ''", "'SSH2 ENCRYPTED ', ''",
            "'PGP ', ' BLOCK'"})
    void findsAPrivateKeyOfEveryUsualKind(String type, String block) {
        String key = "-----BEGIN " + type + "PRIVATE KEY" + block + "-----\n" + made(64) + "\n-----END " + type
                + "PRIVATE KEY" + block + "-----";
        assertThat(Secrets.find("here: " + key)).extracting(Secrets.Finding::kind).containsExactly("private-key");
    }

    @Test
    void aPasswordWithAHashLeftAtTheEndOfACutTitleIsBlanked() {
        assertThat(Secrets.redactTitle("set DB_PASSWORD=Zx9k#Qm4t…", Map.of(), true)).doesNotContain("Zx9k");
    }

    @Test
    void aValueFoundByTwoRulesCountsOnceAsTheMostSpecificKind() {
        String openai = "sk-proj-" + made(100);
        List<Secrets.Finding> found = Secrets.find("export OPENAI_API_KEY=" + openai);
        assertThat(found).extracting(Secrets.Finding::kind).containsExactly("openai-key");
    }

    @Test
    void findsEverySecretInTheOrderTheyAppear() {
        String github = "ghp_" + made(36);
        String password = "Qz7" + made(9);
        String text = "DB_PASSWORD=" + password + "\nand later " + github + " too, and " + github + " again";
        List<Secrets.Finding> found = Secrets.find(text);
        assertThat(found).extracting(Secrets.Finding::kind).containsExactly("password", "github-token", "github-token");
        assertThat(found).extracting(f -> text.substring(f.start(), f.end())).containsExactly(password, github, github);
    }

    @Test
    void positionsCountAsJavaScriptDoes() {
        String github = "ghp_" + made(36);
        String text = "🙂 é 漢字 " + github;
        Secrets.Finding f = Secrets.find(text).getFirst();
        assertThat(f.start()).isEqualTo(text.indexOf(github)); // UTF-16 code units: the emoji counts 2
        assertThat(text.substring(f.start(), f.end())).isEqualTo(github);
    }

    @Test
    void theHintShowsAFewCharactersNeverTheValue() {
        String openai = "sk-proj-" + made(100);
        assertThat(Secrets.hint("openai-key", openai)).isEqualTo("sk-p…" + openai.substring(openai.length() - 4));
        assertThat(Secrets.hint("password", "Qz7abc9x1")).isEqualTo("Qz…");
        assertThat(Secrets.hint("connection-password", "s3cr3t")).isEqualTo("…");
        assertThat(Secrets.hint("private-key", privateKey())).isEqualTo("RSA private key");
        assertThat(Secrets.hint("private-key", "-----BEGIN PRIVATE KEY-----\n" + made(64) + "\n-----END PRIVATE KEY-----"))
                .isEqualTo("Private key");
    }

    @Test
    void theFingerprintIsTheSha256OfTheValue() {
        assertThat(Secrets.fingerprint("abc")).isEqualTo(Text.sha256("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    @Test
    void everyKindHasAPlainLabel() {
        secrets().map(a -> (String) a.get()[0]).distinct().forEach(kind ->
                assertThat(Secrets.label(kind)).isNotBlank().doesNotContain("-"));
        assertThat(Secrets.label("openai-key")).isEqualTo("OpenAI API key");
        assertThat(Secrets.label("connection-password")).isEqualTo("Password in a connection string");
    }

    @Test
    void theTextAroundAValueStaysOnItsLineWithOtherSecretsMasked() {
        String github = "ghp_" + made(36);
        String other = "glpat-" + made(20);
        String text = "first line\nclone with " + github + " or " + other + " today\nnext line";
        List<Secrets.Finding> found = Secrets.find(text);
        Secrets.Around around = Secrets.around(text, found, found.getFirst());
        assertThat(around.before()).isEqualTo("clone with ");
        assertThat(around.after()).isEqualTo(" or ••• today");

        String longLine = "x".repeat(200) + " " + github + " " + "y".repeat(200);
        Secrets.Finding f = Secrets.find(longLine).getFirst();
        Secrets.Around cut = Secrets.around(longLine, List.of(f), f);
        assertThat(cut.before()).isEqualTo("…" + "x".repeat(Secrets.AROUND - 1) + " ");
        assertThat(cut.after()).isEqualTo(" " + "y".repeat(Secrets.AROUND - 1) + "…");
        // glued to other letters it is part of a longer word, not a token
        assertThat(Secrets.find("x" + github)).isEmpty();
    }

    @Test
    void theTextAroundNeverSplitsACharacter() {
        String github = "ghp_" + made(36);
        // 50 emoji are 100 code units: with the space, the window would start in the middle of one
        String text = "🙂".repeat(Secrets.AROUND) + " " + github;
        Secrets.Finding f = Secrets.find(text).getFirst();
        String before = Secrets.around(text, List.of(f), f).before();
        assertThat(before.codePoints().noneMatch(c -> c >= 0xD800 && c <= 0xDFFF)).isTrue();
        assertThat(before).startsWith("…🙂").endsWith("🙂 ");
    }

    /** The check of the chats reads only the first 8 million characters; blanking out, before it leaves, all of it. */
    @Test
    void redactingReadsAllOfAVeryLongText() {
        String github = "ghp_" + made(36);
        String text = "x ".repeat(Batches.MAX_CHARS / 2 + 10) + "token " + github + " end";
        assertThat(Secrets.find(text)).isEmpty();
        assertThat(Secrets.redact(text)).doesNotContain(github).endsWith("token [GitHub token removed] end")
                .hasSize(text.length() - github.length() + "[GitHub token removed]".length());
    }

    @Test
    void largeTextsAreCheckedQuickly() {
        String hostile = ("-----BEGIN RSA PRIVATE KEY-----\n" + made(60) + "\n").repeat(2_000)
                + ("PASSWORD=" + "a1".repeat(150) + " \n").repeat(3_000)
                + "eyJ".repeat(100_000) + " "
                + ("sk-" + "x".repeat(300) + " ").repeat(1_000)
                + ("postgres://u:" + "p".repeat(300) + " ").repeat(1_000)
                + "my password is ".repeat(10_000)
                + ("my password is " + "abcd-".repeat(38) + "a1b2 ").repeat(1_000)
                + "A".repeat(200_000) + " " + "PASSWORD".repeat(20_000) + " "
                + ("--" + "a-".repeat(100) + " ").repeat(1_000)
                + "password=\\\"".repeat(10_000)
                + (" TOKEN=" + "a.".repeat(99) + "1").repeat(1_000);
        long start = System.nanoTime();
        Secrets.find(hostile);
        long millis = (System.nanoTime() - start) / 1_000_000;
        assertThat(hostile.length()).isGreaterThan(1_500_000);
        assertThat(millis).as("checking %,d characters", hostile.length()).isLessThan(3_000);
    }

    /** A command is read once, however many lines go on after it and however often its name stands in them. */
    @ParameterizedTest
    @ValueSource(strings = {"curl ", "mysql ", "net use ", "curl -u a: ", "curl \"; "})
    void manyContinuedLinesAreCheckedQuickly(String start) {
        String hostile = (start.repeat(300 / start.length()) + " \\\n").repeat(3_500);
        assertThat(hostile.length()).isGreaterThan(1_000_000);
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> Secrets.find(hostile));
    }

    /** The same for the starts of the mid-text and command-line rules, over and over on one line. */
    @ParameterizedTest
    @ValueSource(strings = {"curl ", "curl -u ", "curl -u a:", "curl -u \"a:", "curl \\\n", "mysql ", "mysql -p ",
            "mysql -p'", "net use ", "net use a ", "net use /user:a ", "password: ", "password:", "password=",
            "password is ", "the password = a.", "pw: a-", "api key: ", "a.b-c_d.", "password:aaaaaaaa,"})
    void theStartsOfARuleOverAndOverAreCheckedQuickly(String start) {
        String hostile = start.repeat(300_000 / start.length())
                + (start + "a".repeat(250) + " ").repeat(1_000);
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> Secrets.find(hostile));
    }
}
