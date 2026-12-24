package com.kvn.promptstore.sync;

import com.kvn.promptstore.prompt.PromptService;
import com.kvn.promptstore.secret.BlankedMask;
import com.kvn.promptstore.secret.BlankedMemory;
import com.kvn.promptstore.secret.Secrets;
import com.kvn.promptstore.support.RestartLoop;
import com.kvn.promptstore.support.Text;
import com.kvn.promptstore.web.BadRequestException;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The desktop's side of sync. Off until the user turns it on: the one place this app talks to another computer.
 * The desktop is the master: what was added, edited or deleted here follows in the cloud, never the other way.
 */
@Service
@Profile("!cloud")
public class SyncService {

    private static final Logger log = LoggerFactory.getLogger(SyncService.class);
    private static final int BATCH_ITEMS = 50;
    private static final int BATCH_BYTES = 3 * 1024 * 1024; // the cloud takes 4 MB a request
    /** How much of a conversation's first chat is read for what its name may hold: a long one is not read for each. */
    private static final int NAMED_FROM = 100_000;
    private static final Set<String> THIS_COMPUTER = Set.of("localhost", "127.0.0.1", "[::1]");
    /**
     * The fingerprint in {@code sync_sent} of what was posted and never confirmed. The cloud may hold it, so a delete or
     * a hide must still reach it; it may not, so it still counts as new where room in the cloud matters.
     */
    private static final String UNCONFIRMED = "?";
    /** What follows the reason a removal stopped half way. */
    private static final String TRY_AGAIN = "Sync is now off, so nothing is uploaded again. Choose Remove the cloud "
            + "copy to try again.";
    /** How the word begins about a sign-out the cloud never heard of. */
    private static final String UNTOLD = "Signed out on this PC, but the cloud could not be told.";

    /** Every chat and note that may be sent, with a fingerprint of everything sync carries. */
    private static final String CURRENT = """
            select p.sync_id, 'chat' as kind, md5(json_build_array(w.name, p.prompt, p.response, p.model, p.source,
                       p.conversation_id, p.conversation_title, p.tags)::text) as fingerprint
            from prompt_entry p join workspace w on w.id = p.workspace_id
            where p.ai_hidden_at is null and w.ai_hidden_at is null
            union all
            select n.sync_id, 'note', md5(json_build_array(w.name, b.name, n.title, n.content, n.model, n.source,
                       n.tags)::text)
            from note n join workspace w on w.id = n.workspace_id join notebook b on b.id = n.notebook_id
            where w.ai_hidden_at is null""";

    /**
     * What is to be looked at, of {@link #CURRENT} as c and what was sent as s: changed since it was sent, or sent when
     * something else was blanked (another detector, or fewer values blanked out on this PC).
     */
    private static final String STALE = "(s.fingerprint is distinct from c.fingerprint "
            + "or s.detector is distinct from :detector or coalesce(s.blanked, 0) <> :blanked)";

    /** A token as the cloud makes them. Nothing else goes into a request header: the complaint about it quotes it. */
    private static final Pattern TOKEN = Pattern.compile("pbk_[A-Za-z0-9_-]{1,200}");

    /** How many "Turn off", "Sign out" and "Remove the cloud copy" wait for a running upload to stop. */
    private final AtomicInteger stopping = new AtomicInteger();

    /** After the cloud said its plan is full, the clock leaves new chats alone until then. */
    private long newChatsHeldUntil;
    private volatile boolean paymentFailed;
    private volatile long paymentAsked;

    /** The secret detector's version, which decides what of a chat is blanked; a test raises it. */
    short detector = Secrets.VERSION;

    private final JdbcClient jdbc;
    private final RestartLoop loop;
    /** What was blanked out on this PC: every other copy of it is masked in what is sent; a test watches it. */
    BlankedMemory memory;
    private final JsonMapper json = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public SyncService(JdbcClient jdbc, RestartLoop loop) {
        this.jdbc = jdbc;
        this.loop = loop;
        this.memory = new BlankedMemory(jdbc);
    }

    private record Setting(boolean enabled, String url, String token, OffsetDateTime lastSyncedAt, String lastError,
            String email, String syncedEmail, boolean removalUnfinished, String removalEmail) {
    }

    /**
     * A chat or note to look at. {@code sentHash}: of what was last sent, when only what gets blanked may have changed
     * since (the secret detector, or what was blanked out on this PC); null when it goes whatever it looks like now.
     */
    private record Change(UUID id, String kind, String fingerprint, boolean sentBefore, String sentHash) {

        boolean newChat() {
            return !sentBefore && kind.equals("chat");
        }
    }

    /** A chat or note as it goes, and how many of the values blanked out on this PC were looked for in it. */
    private record Ready(SyncItem item, int blanked) {
    }

    /** One of a batch, written out. */
    private record Queued(Change change, String text, int blanked) {
    }

    private Setting setting() {
        return jdbc.sql("select enabled, url, token, last_synced_at, last_error, account_email, synced_email, "
                + "removal_unfinished, removal_email from sync_setting")
                .query((rs, n) -> new Setting(rs.getBoolean(1), rs.getString(2), rs.getString(3),
                        rs.getObject(4, OffsetDateTime.class), rs.getString(5), rs.getString(6), rs.getString(7),
                        rs.getBoolean(8), rs.getString(9)))
                .optional().orElse(new Setting(false, null, null, null, null, null, null, false, null));
    }

    public SyncStatus status() {
        Setting s = setting();
        long pending = s.token() == null ? 0 : jdbc.sql("with c as (" + CURRENT + ") "
                + "select (select count(*) from c left join sync_sent s using (sync_id) where " + STALE + ") "
                + "     + (select count(*) from sync_sent s where not exists "
                + "        (select 1 from c where c.sync_id = s.sync_id))")
                .param("detector", detector).param("blanked", memory.count()).query(Long.class).single();
        // signed in as another account, that account's upload is what is asked
        boolean removalUnfinished = s.removalUnfinished() && s.token() != null
                && (s.email() == null || s.removalEmail() == null || s.email().equalsIgnoreCase(s.removalEmail()));
        return new SyncStatus(s.enabled(), s.url(), s.token() != null, pending,
                s.lastSyncedAt() == null ? null : s.lastSyncedAt().toInstant(), s.lastError(),
                s.enabled() && paymentFailed ? s.url() + "/profile.html" : null, s.email(), s.syncedEmail(),
                upload(s, "chat"), upload(s, "note"), removalUnfinished);
    }

    private long upload(Setting s, String kind) {
        return s.enabled() || s.token() == null ? 0 : jdbc.sql("with c as (" + CURRENT + ") "
                + "select count(*) from c where kind = ?").param(kind).query(Long.class).single();
    }

    /**
     * A sign-in in the browser gave this computer a token. Sync stays off until {@link #confirm}: nothing is uploaded
     * to an account before the person has seen which one and what.
     */
    public synchronized void signedIn(String url, String token, String email) {
        requireToken(token);
        rememberPastedAccount();
        // signing in ends whatever was wrong before it; a token the cloud still thinks alive is not ended
        jdbc.sql("update sync_setting set last_error = null where not starts_with(coalesce(last_error, ''), ?)")
                .params(UNTOLD).update();
        signOut(); // the token there was, if it was a sign-in's, is not left alive
        String untold = setting().lastError();
        fresh();
        jdbc.sql("""
                insert into sync_setting (enabled, url, token, account_email) values (false, ?, ?, ?)
                on conflict (one) do update set enabled = false, url = excluded.url, token = excluded.token,
                    account_email = excluded.account_email, last_error = ?""")
                .params(address(url), token, email, untold).update();
    }

    /** Before a pasted token is replaced: whose it was, if chats went there and the cloud still says. */
    private void rememberPastedAccount() {
        Setting s = setting();
        if (s.token() == null || s.email() != null || s.syncedEmail() != null
                || jdbc.sql("select count(*) from sync_sent").query(Long.class).single() == 0) {
            return;
        }
        try {
            String email = askPlan(s).path("email").asString("");
            if (!email.isEmpty()) {
                jdbc.sql("update sync_setting set synced_email = ?").params(email).update();
            }
        } catch (SignedOut e) {
            log.debug("The pasted token's account is no longer known");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Yes, upload to the account signed in to. */
    public synchronized void confirm(String shown) {
        Setting s = setting();
        if (s.token() == null || s.email() == null) {
            throw new BadRequestException("Sign in first.");
        }
        if (!s.email().equalsIgnoreCase(shown)) {
            throw new BadRequestException("You are now signed in as " + s.email() + ". Check the account and confirm "
                    + "again.");
        }
        if (s.syncedEmail() != null && !s.syncedEmail().equalsIgnoreCase(s.email())) {
            jdbc.sql("delete from sync_sent").update(); // nothing has been sent to this account
        } else {
            sendAllAgain();
        }
        fresh();
        jdbc.sql("update sync_setting set enabled = true, synced_email = account_email, last_error = null, "
                + "removal_unfinished = false").update();
    }

    /**
     * Forgets the token and turns sync off; a sign-in's token is revoked in the cloud too (a pasted one may be in use by
     * AI tools). What was sent stays in the cloud, what is here stays here.
     */
    public void signOut() {
        afterStoppingUploads(this::endSignIn);
    }

    /** Runs {@code work} once no upload runs; a running one stops before its next request. */
    private void afterStoppingUploads(Runnable work) {
        stopping.incrementAndGet();
        synchronized (this) {
            stopping.decrementAndGet();
            work.run();
        }
    }

    private boolean stopped() {
        return stopping.get() > 0;
    }

    private static void requireToken(String token) {
        if (token == null || !TOKEN.matcher(token).matches()) {
            throw new BadRequestException("That is not a token from PromptBackup Cloud.");
        }
    }

    private void endSignIn() {
        Setting s = setting();
        if (s.token() == null) {
            return;
        }
        String untold = null;
        if (s.email() != null) {
            var request = HttpRequest.newBuilder(URI.create(s.url() + "/api/desktop/token"))
                    .timeout(Duration.ofSeconds(20)).header("Authorization", "Bearer " + s.token()).DELETE().build();
            boolean revoked = false;
            try {
                revoked = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() == 204;
            } catch (IOException e) {
                log.warn("The cloud could not be told of the sign-out: {}", e.toString());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (!revoked) {
                untold = UNTOLD + " Revoke this computer on the account page of " + s.email() + ": " + s.url()
                        + "/profile.html";
            }
        }
        forget(untold);
    }

    /** A sign-in's token that stopped working turns sync off; a pasted one is only reported. */
    private void refused(Setting s) {
        if (s.email() == null) {
            failed("The cloud refused the token. Sign in to sync again.");
            return;
        }
        // revoked on the account page, or by "Remove the cloud copy" on another computer
        forget("This computer was signed out of your cloud account. Nothing more is sent, and what is on this PC "
                + "stays. Sign in to sync again.");
    }

    private void forget(String why) {
        fresh();
        jdbc.sql("update sync_setting set enabled = false, token = null, account_email = null, last_synced_at = null, "
                + "last_error = ?").params(why).update();
    }

    /** What was learnt from the cloud belongs to the account it was learnt from. */
    private void fresh() {
        newChatsHeldUntil = 0;
        paymentFailed = false;
        paymentAsked = 0;
    }

    /**
     * A blank {@code token} keeps the stored one. A new address or token sends everything again. The HTTP API passes
     * neither an address nor a token: those come from a sign-in only.
     */
    public void configure(boolean enabled, String url, String token) {
        if (enabled) {
            synchronized (this) {
                change(true, url, token);
            }
        } else {
            afterStoppingUploads(() -> change(false, url, token));
        }
    }

    private void change(boolean enabled, String url, String token) {
        Setting old = setting();
        String address = url == null || url.isBlank() ? old.url() : address(url.strip());
        boolean moved = !Objects.equals(address, old.url());
        boolean typed = token != null && !token.isBlank();
        if (typed) {
            requireToken(token.strip());
        }
        if (moved && !typed && old.token() != null) {
            // the saved token belongs to the old address: it is never sent to another one
            throw new BadRequestException("A new cloud address needs its token pasted again.");
        }
        String key = typed ? token.strip() : old.token();
        if (enabled && (address == null || key == null)) {
            throw new BadRequestException("Sync needs the cloud address and a token.");
        }
        boolean newToken = typed && !key.equals(old.token());
        if (enabled && !newToken && old.email() != null && !old.email().equalsIgnoreCase(old.syncedEmail())) {
            // a page opened before the sign-in must not upload to an account nobody has been shown
            throw new BadRequestException("Signed in as " + old.email() + ". Open Backup & restore again and confirm "
                    + "that account first.");
        }
        fresh(); // another account, maybe: ask again
        if (key != null && (moved || !key.equals(old.token()))) {
            sendAllAgain();
        }
        jdbc.sql("""
                insert into sync_setting (enabled, url, token) values (?, ?, ?)
                on conflict (one) do update set enabled = excluded.enabled, url = excluded.url,
                    token = excluded.token, last_error = null,
                    removal_unfinished = sync_setting.removal_unfinished and not excluded.enabled""")
                .params(enabled, address, key).update();
        if (newToken) {
            jdbc.sql("update sync_setting set account_email = null").update(); // a pasted token: whose isn't known
        }
    }

    /** The next run sends everything again; the rows stay, so deletes still follow. */
    private void sendAllAgain() {
        jdbc.sql("update sync_sent set fingerprint = '' where fingerprint <> ?").params(UNCONFIRMED).update();
    }

    static String address(String url) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("That is not a web address.");
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        boolean safe = "https".equalsIgnoreCase(uri.getScheme())
                || "http".equalsIgnoreCase(uri.getScheme()) && THIS_COMPUTER.contains(host);
        if (host.isEmpty() || !safe || uri.getUserInfo() != null) {
            throw new BadRequestException("The cloud address must start with https://");
        }
        return uri.getScheme() + "://" + uri.getRawAuthority();
    }

    @Scheduled(initialDelayString = "${promptstore.sync.first-ms:30000}",
            fixedDelayString = "${promptstore.sync.every-ms:300000}")
    void onTheClock() {
        if (loop.paused()) { // it reads every chat: paused with the other such jobs (RestartLoop); "Sync now" still works
            return;
        }
        try {
            sync(false);
        } catch (RuntimeException e) {
            log.warn("Sync did not run: {}", e.toString()); // the database may not be up yet
        }
    }

    /** Asked for by hand: everything is tried, held back or not. */
    public synchronized void syncNow() {
        sync(true);
    }

    /**
     * One run. "Turn off", "Sign out" and "Remove the cloud copy" do not wait for the end of it: it stops before its
     * next request to the cloud.
     */
    private synchronized void sync(boolean asked) {
        Setting s = setting();
        if (!s.enabled() || stopped()) {
            return;
        }
        try {
            List<UUID> gone = jdbc.sql("with c as (" + CURRENT + ") select s.sync_id from sync_sent s "
                    + "where not exists (select 1 from c where c.sync_id = s.sync_id)").query(UUID.class).list();
            List<Change> changed = jdbc.sql("with c as (" + CURRENT + ") "
                    + "select c.sync_id, c.kind, c.fingerprint, coalesce(s.fingerprint, :new) <> :new as sent, "
                    + "case when s.fingerprint = c.fingerprint then s.sent_hash end from c "
                    + "left join sync_sent s using (sync_id) where " + STALE + " "
                    // what needs no room in the cloud goes first
                    + "order by (coalesce(s.fingerprint, :new) = :new and c.kind = 'chat')")
                    .param("new", UNCONFIRMED).param("detector", detector).param("blanked", memory.count())
                    .query((rs, n) -> new Change(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                            rs.getBoolean(4), rs.getString(5)))
                    .list();
            // asked before anything is sent: a computer revoked on the account page sends nothing more. By hand also
            // with nothing new: "Sync now" must not say all is in the cloud once another computer has removed it
            boolean news = !gone.isEmpty() || !changed.isEmpty();
            JsonNode plan = news || asked ? askPlan(s) : null;
            delete(s, gone);
            boolean held = !asked && System.currentTimeMillis() < newChatsHeldUntil
                    && changed.stream().anyMatch(Change::newChat);
            // an upgrade, or room made in the cloud, is noticed at the next tick, not when the hold runs out
            if (held && plan.path("room").asBoolean(false)) {
                held = false;
                newChatsHeldUntil = 0;
            }
            boolean skipped = held && changed.removeIf(Change::newChat);
            String problem = send(s, changed);
            if (stopped()) {
                return; // what stops it says how sync stands now
            }
            if (problem == null && skipped) {
                problem = fullMessage(s);
            }
            jdbc.sql("update sync_setting set last_synced_at = now(), last_error = ?").params(problem).update();
        } catch (IOException e) {
            failed("The cloud could not be reached. It will be tried again.");
        } catch (SignedOut e) {
            refused(s);
            return;
        } catch (Refused e) {
            failed(e.getMessage() + e.whileSyncing);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        if (stopped()) {
            return;
        }
        // also when sending failed: a failed payment may well be why
        try {
            askAboutPayment(s);
        } catch (SignedOut e) {
            refused(s);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Whether the cloud account's last payment failed. Asked at most hourly while all is well, so an idle PC doesn't
     * keep the cloud awake; an older cloud, or no answer, changes nothing.
     */
    private void askAboutPayment(Setting s) throws InterruptedException {
        if (!paymentFailed && System.currentTimeMillis() - paymentAsked < Duration.ofHours(1).toMillis()) {
            return;
        }
        askPlan(s);
    }

    /** The cloud's plan notice; empty from an older cloud or without an answer. */
    private JsonNode askPlan(Setting s) throws InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(s.url() + "/api/sync/plan")).timeout(Duration.ofSeconds(20))
                .header("Authorization", "Bearer " + s.token()).GET().build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 401) {
                throw new SignedOut();
            }
            if (response.statusCode() == 200) {
                JsonNode plan = json.readTree(response.body());
                paymentFailed = plan.path("paymentFailed").asBoolean(false);
                paymentAsked = System.currentTimeMillis();
                return plan;
            }
        } catch (IOException | tools.jackson.core.JacksonException e) {
            log.debug("The cloud's plan could not be read: {}", e.toString());
        }
        return json.createObjectNode();
    }

    /**
     * Deletes from the cloud everything sync put there, from this computer or any other, then turns sync off and forgets
     * the token.
     */
    public void removeCloudCopy() {
        afterStoppingUploads(this::removeSent);
    }

    private void removeSent() {
        Setting s = setting();
        if (s.token() == null) {
            return;
        }
        // off before anything is removed: however this ends, the next run must not upload it all again
        jdbc.sql("update sync_setting set enabled = false, removal_unfinished = true, removal_email = account_email")
                .update();
        try {
            // the cloud knows what sync made there, a batch at a time; to the end, whoever else waits
            Set<UUID> gone = new HashSet<>();
            SyncResult removed;
            int repeats = 0; // batches with nothing new: a few can be an upload that was under way, not for ever
            do {
                removed = post(s, "/api/sync/remove-made", "[]");
                repeats = gone.addAll(removed.done()) ? 0 : repeats + 1;
            } while (!removed.done().isEmpty() && repeats < 3);
            if (!removed.failed().isEmpty() || !removed.done().isEmpty()) {
                throw stoppedHalfWay("Not everything could be removed from the cloud. " + TRY_AGAIN);
            }
            post(s, "/api/sync/remove-names", "[]"); // the workspace and notebook names sync made there
        } catch (IOException e) {
            throw stoppedHalfWay("The cloud could not be reached. " + TRY_AGAIN);
        } catch (SignedOut e) {
            // "Sign out" first: there is no "Sign in" button while the token is kept
            throw stoppedHalfWay("The cloud no longer accepts this computer. Sync is now off. Choose Sign out, sign "
                    + "in again, then choose Remove the cloud copy.");
        } catch (Refused e) {
            throw stoppedHalfWay(e.getMessage() + " " + TRY_AGAIN);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        // what was sent there is gone; what another account was sent is still there, and still known
        if (s.email() == null || s.syncedEmail() == null || s.email().equalsIgnoreCase(s.syncedEmail())) {
            jdbc.sql("delete from sync_sent").update();
        }
        jdbc.sql("update sync_setting set removal_unfinished = false").update();
        signOut();
    }

    /** Why a removal stopped half way: said now, and under "Sync to cloud" until sync is turned on again. */
    private BadRequestException stoppedHalfWay(String why) {
        failed(why);
        return new BadRequestException(why);
    }

    private void failed(String message) {
        jdbc.sql("update sync_setting set last_error = ?").params(message).update();
    }

    /** Deletes these from the cloud; one that could not be deleted is tried again next run. */
    private void delete(Setting s, List<UUID> ids) throws IOException, InterruptedException {
        for (int from = 0; from < ids.size() && !stopped(); from += BATCH_ITEMS) {
            List<UUID> batch = ids.subList(from, Math.min(ids.size(), from + BATCH_ITEMS));
            SyncResult result = post(s, "/api/sync/bulk-delete", json.writeValueAsString(batch));
            for (UUID id : result.done()) {
                jdbc.sql("delete from sync_sent where sync_id = ?").params(id).update();
            }
        }
    }

    /**
     * Sends in batches; returns the first thing that could not be sent, or null. Once the cloud says its plan is full,
     * the rest of the new chats wait for the next run instead of all being uploaded only to be refused.
     */
    private String send(Setting s, List<Change> changes) throws IOException, InterruptedException {
        var sent = new Sent();
        List<Queued> batch = new ArrayList<>();
        int bytes = 0;
        for (Change change : changes) {
            if (stopped() || sent.full && change.newChat()) {
                break; // asked to stop, or only new chats are left
            }
            var tooLarge = tooLargeIn(change);
            if (tooLarge.isPresent()) {
                sent.problem(tooLargeMessage(change, tooLarge.get()));
                continue;
            }
            Ready ready = read(change, sent);
            if (ready == null) {
                continue; // deleted since the list was made: the next run sees it
            }
            String text = json.writeValueAsString(ready.item());
            if (Text.sha256(text).equals(change.sentHash())) {
                // nothing of it is blanked differently: sending it would only bring back what was deleted there
                jdbc.sql("update sync_sent set detector = ?, blanked = ? where sync_id = ?")
                        .params(detector, ready.blanked(), change.id()).update();
                continue;
            }
            int size = text.getBytes(StandardCharsets.UTF_8).length;
            if (size > BATCH_BYTES) {
                sent.problem(tooLargeMessage(change, ready.item().workspace()));
                continue;
            }
            if (batch.size() == BATCH_ITEMS || bytes + size > BATCH_BYTES) {
                flush(s, batch, sent);
                bytes = 0;
                if (sent.full && change.newChat()) {
                    break;
                }
            }
            batch.add(new Queued(change, text, ready.blanked()));
            bytes += size;
        }
        flush(s, batch, sent);
        if (sent.full) {
            newChatsHeldUntil = System.currentTimeMillis() + Duration.ofHours(1).toMillis();
        } else if (changes.stream().anyMatch(Change::newChat)) {
            newChatsHeldUntil = 0; // there is room again
        }
        return sent.problem;
    }

    /** What one run has learnt so far. */
    private static final class Sent {
        String problem;
        boolean full;
        /** What was blanked out on this PC, as last read; null until the first chat or note is. */
        BlankedMask mask;

        void problem(String message) {
            problem = problem == null ? message : problem;
        }
    }

    private void flush(Setting s, List<Queued> batch, Sent sent) throws IOException, InterruptedException {
        if (batch.isEmpty() || stopped()) {
            return;
        }
        // noted before posting: the answer may be lost after the cloud saved them, and what it holds is then not known
        for (Queued q : batch) {
            jdbc.sql("insert into sync_sent (sync_id, kind, fingerprint) values (?, ?, ?) "
                    + "on conflict (sync_id) do update set sent_hash = null")
                    .params(q.change().id(), q.change().kind(), UNCONFIRMED).update();
        }
        SyncResult result = post(s, "/api/sync",
                batch.stream().map(Queued::text).collect(Collectors.joining(",", "[", "]")));
        for (Queued q : batch) {
            if (result.done().contains(q.change().id())) {
                jdbc.sql("update sync_sent set fingerprint = ?, detector = ?, blanked = ?, sent_hash = ? "
                        + "where sync_id = ?")
                        .params(q.change().fingerprint(), detector, q.blanked(), Text.sha256(q.text()),
                                q.change().id())
                        .update();
            }
        }
        batch.clear();
        for (SyncResult.Failed failed : result.failed()) {
            boolean full = "chat_limit".equals(failed.code());
            sent.full = sent.full || full;
            sent.problem(full ? fullMessage(s) : failed.message());
        }
    }

    /**
     * In the desktop's own words: the cloud's would read here as "delete your chats", and deleting on this PC only
     * moves the cloud copy to the cloud's Recently deleted, which still counts.
     */
    private static String fullMessage(Setting s) {
        return "Your free cloud plan is full, so new chats are waiting on this PC. To make room, delete chats in your "
                + "cloud account and empty Recently deleted there, or upgrade to Pro at " + s.url() + "/profile.html. "
                + "Keep your chats here: deleting them on this PC does not make room.";
    }

    private static String tooLargeMessage(Change change, String workspace) {
        return "A " + change.kind() + " in \"" + workspace + "\" is too large to sync.";
    }

    /**
     * The workspace of a chat or note far too large to send, found from its stored size: a chat can be many megabytes,
     * and reading, blanking and writing one out as JSON every few minutes would run the app out of memory. Twice the
     * most a request takes, as blanking a key can make a text shorter.
     */
    private Optional<String> tooLargeIn(Change change) {
        String sizes = change.kind().equals("chat")
                ? "prompt_entry t join workspace w on w.id = t.workspace_id "
                        + "where t.sync_id = ? and octet_length(t.prompt) + octet_length(t.response) > ?"
                : "note t join workspace w on w.id = t.workspace_id where t.sync_id = ? and octet_length(t.content) > ?";
        return jdbc.sql("select w.name from " + sizes).params(change.id(), 2L * BATCH_BYTES)
                .query(String.class).optional();
    }

    /**
     * The chat or note as it goes to the cloud, with every key and password PromptBackup recognises blanked, and every
     * copy of one blanked out on this PC; null when it is gone, or was hidden from AI tools after the run listed what to
     * send.
     */
    private Ready read(Change change, Sent run) {
        Optional<Function<Masking, SyncItem>> row;
        if (change.kind().equals("chat")) {
            // every chat carries its conversation's name, which is usually taken from the first question: what is
            // recognised there is looked for too
            row = jdbc.sql("""
                    select p.*, w.name as workspace, f.first_prompt, f.first_response
                    from prompt_entry p join workspace w on w.id = p.workspace_id
                    left join lateral (
                        select left(prompt, ?) as first_prompt, left(response, ?) as first_response from prompt_entry
                        where workspace_id = p.workspace_id and conversation_id = p.conversation_id
                            and p.conversation_title is not null
                        order by created_at, id limit 1) f on true
                    where p.sync_id = ? and p.ai_hidden_at is null and w.ai_hidden_at is null""")
                    .params(NAMED_FROM, NAMED_FROM, change.id())
                    .query((rs, n) -> chat(change.id(), rs)).optional();
        } else {
            row = jdbc.sql("""
                    select n.*, w.name as workspace, b.name as notebook from note n
                    join workspace w on w.id = n.workspace_id join notebook b on b.id = n.notebook_id
                    where n.sync_id = ? and w.ai_hidden_at is null""").params(change.id())
                    .query((rs, n) -> note(change.id(), rs)).optional();
        }
        return row.map(blank -> {
            // looked at after the row is read: values are kept before a chat is blanked out, so one read blanked has
            // them. In a run they are only added, so the same count is the same list
            if (run.mask == null || run.mask.count() != memory.count()) {
                run.mask = memory.mask();
            }
            return new Ready(blank.apply(new Masking(run.mask)), run.mask.count());
        }).orElse(null);
    }

    /** The values blanked out on this PC, as found in the texts of one chat or note. */
    private static final class Masking {
        private final BlankedMask mask;
        /** What was found, in small letters, as a tag holds it. */
        private final Set<String> found = new HashSet<>();

        Masking(BlankedMask mask) {
            this.mask = mask;
        }

        List<int[]> in(String text) {
            List<int[]> at = mask.in(text);
            at.forEach(part -> found.add(text.substring(part[0], part[1]).toLowerCase(Locale.ROOT)));
            return at;
        }

        /** A name or label with the copies masked, and nothing else blanked. */
        String mask(String text) {
            return mask.mask(text);
        }

        boolean holds(String tag) {
            return found.stream().anyMatch(tag::contains) || !mask.in(tag).isEmpty();
        }
    }

    /** Reads a chat's row; what it returns blanks it. */
    private static Function<Masking, SyncItem> chat(UUID id, ResultSet rs) throws SQLException {
        String prompt = rs.getString("prompt");
        String response = rs.getString("response");
        String name = rs.getString("conversation_title");
        String firstPrompt = rs.getString("first_prompt");
        String firstResponse = rs.getString("first_response");
        String workspace = rs.getString("workspace");
        String model = rs.getString("model");
        String source = rs.getString("source");
        String conversation = rs.getString("conversation_id");
        List<String> tags = strings(rs, "tags");
        List<String> autoTags = strings(rs, "auto_tags");
        Instant created = created(rs);
        return masking -> {
            var found = Secrets.found(prompt, response, name, firstPrompt, firstResponse);
            String sentPrompt = Secrets.redact(prompt, found, masking.in(prompt));
            String sentResponse = Secrets.redact(response, found, masking.in(response));
            String sentName = name == null ? null
                    : Secrets.redactTitle(name, found, cut(name), masking.in(name));
            boolean blanked = !Objects.equals(sentPrompt, prompt) || !Objects.equals(sentResponse, response)
                    || !Objects.equals(sentName, name);
            return new SyncItem("chat", id, masking.mask(workspace), null, null, sentPrompt, sentResponse, null,
                    masking.mask(model), masking.mask(source), conversation, sentName,
                    tags(tags, autoTags, found, masking, blanked), created);
        };
    }

    /** Reads a note's row; what it returns blanks it. */
    private static Function<Masking, SyncItem> note(UUID id, ResultSet rs) throws SQLException {
        String title = rs.getString("title");
        String content = rs.getString("content");
        String from = rs.getString("source_prompt");
        String workspace = rs.getString("workspace");
        String notebook = rs.getString("notebook");
        String model = rs.getString("model");
        String source = rs.getString("source");
        List<String> tags = strings(rs, "tags");
        List<String> autoTags = strings(rs, "auto_tags");
        Instant created = created(rs);
        return masking -> {
            var found = Secrets.found(from, content, title);
            String sentContent = Secrets.redact(content, found, masking.in(content));
            // a title taken from the text is taken again from the blanked text, where the key is still whole: taking
            // it drops *, _ and backticks and cuts it to fit
            String base = title.equals(Text.deriveTitle(from, content))
                    ? Text.deriveTitle(Secrets.redact(from, found, masking.in(from)), sentContent) : title;
            String sentTitle = Secrets.redactTitle(base, found, cut(base), masking.in(base));
            boolean blanked = !sentTitle.equals(title) || !Objects.equals(sentContent, content);
            return new SyncItem("note", id, masking.mask(workspace), masking.mask(notebook), sentTitle, null, null,
                    sentContent, masking.mask(model), masking.mask(source), null, null,
                    tags(tags, autoTags, found, masking, blanked), created);
        };
    }

    /** Whether a title may have been cut to fit: an import cuts a conversation's name without saying so with "…". */
    private static boolean cut(String title) {
        return title.endsWith("…")
                || title.codePointCount(0, title.length()) >= PromptService.MAX_CONVERSATION_TITLE;
    }

    /**
     * The tags to send. Where something was blanked, those the app took from the text are left out, as they can be
     * pieces of a key (the cloud tags the blanked text itself), and so is any tag that holds a distinctive value found
     * or one blanked out on this PC.
     */
    private static List<String> tags(List<String> all, List<String> auto, Map<String, String> found, Masking masking,
            boolean blanked) {
        var tags = new ArrayList<>(all);
        if (blanked) {
            tags.removeAll(auto);
        }
        tags.removeIf(tag -> masking.holds(tag) || found.keySet().stream().filter(Secrets::distinctive)
                .anyMatch(value -> tag.contains(value.toLowerCase(Locale.ROOT))));
        return tags;
    }

    private static List<String> strings(ResultSet rs, String column) throws SQLException {
        Array array = rs.getArray(column);
        return array == null ? List.of() : List.of((String[]) array.getArray());
    }

    private static Instant created(ResultSet rs) throws SQLException {
        return rs.getObject("created_at", OffsetDateTime.class).toInstant();
    }

    /** The cloud no longer takes the token: revoked, or the account is gone. */
    private static final class SignedOut extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    /** The cloud said no: the message is for the user. */
    private static final class Refused extends RuntimeException {
        private static final long serialVersionUID = 1L;
        /** What to add while syncing, where the next run carries on by itself. */
        private final String whileSyncing;

        Refused(String message) {
            this(message, "");
        }

        Refused(String message, String whileSyncing) {
            super(message);
            this.whileSyncing = whileSyncing;
        }
    }

    private SyncResult post(Setting s, String path, String body) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(s.url() + path)).timeout(Duration.ofSeconds(60))
                .header("Authorization", "Bearer " + s.token()).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        int status = response.statusCode();
        if (status == 200) {
            return result(response.body());
        }
        if (status == 401) {
            throw new SignedOut();
        }
        if (status == 429) {
            throw new Refused("The cloud asked to slow down.", " The rest goes next time.");
        }
        String detail = null;
        try {
            detail = json.readTree(response.body()).path("detail").asString(null);
        } catch (RuntimeException e) {
            // not JSON: the status says enough
        }
        throw new Refused(detail != null ? detail : "The cloud answered with error " + status + ".");
    }

    /** What a 200 answer says. A proxy or a network sign-in page says 200 too, with a page of its own. */
    private SyncResult result(String body) {
        try {
            SyncResult result = json.readValue(body, SyncResult.class);
            if (result != null && result.done() != null && result.failed() != null) {
                return result;
            }
        } catch (tools.jackson.core.JacksonException e) {
            log.debug("The cloud's answer could not be read: {}", e.toString());
        }
        throw new Refused("The cloud's answer could not be read. A proxy or a network sign-in page may be in the way.",
                " It will be tried again.");
    }
}
