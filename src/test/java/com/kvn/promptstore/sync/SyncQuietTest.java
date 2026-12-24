package com.kvn.promptstore.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kvn.promptstore.ApiTestSupport;
import com.kvn.promptstore.support.RestartLoops;
import com.kvn.promptstore.web.BadRequestException;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * With sync off the app sends nothing at all, and what is too big to send is said so without being read into memory.
 * The app's own {@link SyncService} against a server that counts every request it gets.
 */
class SyncQuietTest extends ApiTestSupport {

    private final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    private HttpServer cloud;
    private String url;
    /** What happens while the cloud is answering, set by a test. */
    private volatile Runnable whileAsked = () -> { };
    private volatile Runnable whileReceiving = () -> { };
    private volatile String givenToken = "pbk_x";
    /** What the cloud answers to the question that opens a run: 401 when it no longer takes the token. */
    private volatile int planStatus = 200;
    /** How the cloud answers the last step of "Remove the cloud copy"; 0: the connection drops without an answer. */
    private volatile int namesStatus = 200;
    private volatile int receivingStatus = 200;
    /** Whether the cloud answers that it stored what was sent: the next run then has nothing new. */
    private volatile boolean storing;
    /** The path a proxy or a network sign-in page answers, with 200 and {@link #strangeAnswer}. */
    private volatile String strangePath;
    private volatile String strangeAnswer = "<html>Sign in to this network</html>";

    @Autowired
    SyncService sync;

    @BeforeEach
    void cloud() throws IOException {
        forget();
        cloud = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        cloud.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(exchange.getRequestMethod() + " " + path + " " + body);
            if (path.equals("/api/sync/plan")) {
                whileAsked.run();
            } else if (path.equals("/api/sync")) {
                whileReceiving.run();
            }
            byte[] answer = (path.equals("/api/sync/plan") ? "{}"
                    : path.equals("/api/desktop/token")
                            ? "{\"token\":\"" + givenToken + "\",\"email\":\"a@b.test\"}"
                            : "{\"done\":[],\"failed\":[]}").getBytes(StandardCharsets.UTF_8);
            if (storing && path.equals("/api/sync")) {
                answer = ("{\"done\":[" + Pattern.compile("\"id\":\"([0-9a-f-]{36})\"").matcher(body).results()
                        .map(id -> "\"" + id.group(1) + "\"").collect(Collectors.joining(",")) + "],\"failed\":[]}")
                        .getBytes(StandardCharsets.UTF_8);
            }
            if (path.equals(strangePath)) {
                answer = strangeAnswer.getBytes(StandardCharsets.UTF_8);
            }
            int status = path.equals("/api/sync/plan") ? planStatus
                    : path.equals("/api/sync/remove-names") ? namesStatus
                    : path.equals("/api/sync") ? receivingStatus : 200;
            if (status != 0) {
                exchange.sendResponseHeaders(status, answer.length);
                exchange.getResponseBody().write(answer);
            }
            exchange.close();
        });
        cloud.start();
        url = "http://127.0.0.1:" + cloud.getAddress().getPort();
        postJson("/api/prompts", java.util.Map.of("workspace", "quiet", "prompt", "stays here", "response", "a"));
    }

    @AfterEach
    void forget() {
        if (cloud != null) {
            cloud.stop(0);
        }
        jdbc.sql("delete from sync_sent").update();
        jdbc.sql("delete from sync_setting").update();
        jdbc.sql("delete from prompt_entry where prompt like 'quiet-big-%'").update();
    }

    private void everythingTheAppDoesOnItsOwn() {
        sync.onTheClock();
        sync.syncNow();
        sync.status();
    }

    @Test
    void offWithAnAddressAndATokenSavedSendsNothing() {
        sync.configure(false, url, "pbk_x");

        everythingTheAppDoesOnItsOwn();

        assertThat(requests).isEmpty();
    }

    @Test
    void signedInButNotConfirmedSendsNothing() {
        sync.signedIn(url, "pbk_x", "a@b.test");

        everythingTheAppDoesOnItsOwn();

        assertThat(requests).isEmpty();
        assertThat(sync.status().enabled()).isFalse();
    }

    @Test
    void signingInAgainTakesAwayTheWordThatThisComputerWasSignedOut() {
        sync.signedIn(url, "pbk_x", "a@b.test");
        sync.confirm("a@b.test");
        planStatus = 401;
        sync.syncNow();
        assertThat(sync.status().lastError()).contains("was signed out of your cloud account");

        sync.signedIn(url, "pbk_y", "a@b.test");

        assertThat(sync.status().lastError()).isNull();
    }

    /** The stand-in answers 200, not 204, to the revoke: the old token is still alive there, so it is still said. */
    @Test
    void aSignOutTheCloudNeverHeardOfIsStillSaidAfterSigningInAgain() {
        sync.signedIn(url, "pbk_x", "a@b.test");
        sync.signOut();
        assertThat(sync.status().lastError()).contains("the cloud could not be told");

        sync.signedIn(url, "pbk_y", "a@b.test");

        assertThat(sync.status().lastError()).contains("the cloud could not be told");
    }

    @Test
    void turnedOffAfterSyncingSendsNothingMore() {
        sync.configure(true, url, "pbk_x");
        sync.syncNow();
        assertThat(requests).isNotEmpty();
        sync.configure(false, url, null);
        int before = requests.size();
        postJson("/api/prompts", java.util.Map.of("workspace", "quiet", "prompt", "written afterwards", "response", "a"));

        everythingTheAppDoesOnItsOwn();

        assertThat(requests).hasSize(before);
    }

    /** Another computer removed the cloud copy: asked by hand, this one must not go on saying all is there. */
    @Test
    void syncNowWithNothingNewFindsThatThisComputerWasSignedOut() {
        everythingSyncedWithASignIn();
        planStatus = 401;

        sync.syncNow();

        assertThat(sync.status().lastError()).contains("was signed out of your cloud account");
        assertThat(sync.status().enabled()).isFalse();
    }

    /** An idle PC asks the cloud at most hourly: a run on the clock with nothing new is quiet. */
    @Test
    void aRunOnTheClockWithNothingNewSendsNoRequestWithinTheHour() {
        everythingSyncedWithASignIn();
        int before = requests.size();

        sync.onTheClock();

        assertThat(requests).hasSize(before);
    }

    private void everythingSyncedWithASignIn() {
        storing = true;
        sync.signedIn(url, "pbk_x", "a@b.test");
        sync.confirm("a@b.test");
        sync.syncNow();
        assertThat(sync.status().pending()).isZero();
    }

    /** A removal that stops at its last step leaves sync off: the next run must not upload again what it removed. */
    @ParameterizedTest
    @ValueSource(ints = {0, 401, 404, 429, 500})
    void aRemovalThatFailsLeavesSyncOffSoThatNothingGoesUpAgain(int answer) {
        sync.configure(true, url, "pbk_x");
        sync.syncNow();
        namesStatus = answer;

        assertThatThrownBy(sync::removeCloudCopy).isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Sync is now off").hasMessageNotContaining("next time");

        assertThat(sync.status().enabled()).isFalse();
        assertThat(sync.status().hasToken()).as("kept, to try again").isTrue();
        assertThat(sync.status().removalUnfinished()).as("so the first upload is not offered").isTrue();
        int before = requests.size();
        everythingTheAppDoesOnItsOwn();
        assertThat(requests).hasSize(before);
    }

    /** One refusal asks for a sign-out and a sign-in: after those the removal is still what is unfinished. */
    @Test
    void anUnfinishedRemovalIsRememberedUntilSyncIsChosenAgain() {
        sync.signedIn(url, "pbk_x", "a@b.test");
        sync.confirm("a@b.test");
        sync.syncNow();
        assertThat(sync.status().removalUnfinished()).isFalse();
        namesStatus = 500;
        assertThatThrownBy(sync::removeCloudCopy).isInstanceOf(BadRequestException.class);

        sync.signOut();
        assertThat(sync.status().removalUnfinished()).as("nothing to remove it with").isFalse();
        sync.signedIn(url, "pbk_y", "other@b.test");
        assertThat(sync.status().removalUnfinished()).as("nothing went to this account").isFalse();
        sync.signedIn(url, "pbk_z", "A@b.test");
        assertThat(sync.status().removalUnfinished()).isTrue();

        sync.confirm("A@b.test");

        assertThat(sync.status().removalUnfinished()).isFalse();
        sync.configure(false, url, null);
        assertThat(sync.status().removalUnfinished()).isFalse();
    }

    /** A cloud that keeps saying it removed the same row is not asked for ever. */
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aRemovalThatGetsNowhereStops() {
        sync.configure(true, url, "pbk_x");
        strangePath = "/api/sync/remove-made";
        strangeAnswer = "{\"done\":[\"" + UUID.randomUUID() + "\"],\"failed\":[]}";

        assertThatThrownBy(sync::removeCloudCopy).isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Not everything could be removed from the cloud.");

        assertThat(sync.status().removalUnfinished()).isTrue();
        assertThat(requests.stream().filter(r -> r.contains("/api/sync/remove-made"))).hasSizeLessThan(10);
    }

    /** A computer that never sent anything can remove the copy too, and is not asked to upload if that stops. */
    @Test
    void aRemovalThatStopsOnAComputerThatNeverSyncedIsUnfinishedThereToo() {
        sync.signedIn(url, "pbk_x", "a@b.test");
        namesStatus = 500;

        assertThatThrownBy(sync::removeCloudCopy).isInstanceOf(BadRequestException.class);

        assertThat(sync.status().removalUnfinished()).isTrue();
    }

    /** What went to one account is still known after another account's copy is removed. */
    @Test
    void removingAnotherAccountsCopyKeepsTheRecordsOfTheFirst() {
        sync.signedIn(url, "pbk_x", "a@b.test");
        sync.confirm("a@b.test");
        sync.syncNow();
        long sent = jdbc.sql("select count(*) from sync_sent").query(Long.class).single();
        assertThat(sent).isPositive();
        sync.signedIn(url, "pbk_y", "other@b.test");

        sync.removeCloudCopy();

        assertThat(jdbc.sql("select count(*) from sync_sent").query(Long.class).single()).isEqualTo(sent);
    }

    @Test
    void turningOffKeepsAnUnfinishedRemovalAndTurningOnEndsIt() {
        sync.configure(true, url, "pbk_x");
        sync.syncNow();
        namesStatus = 500;
        assertThatThrownBy(sync::removeCloudCopy).isInstanceOf(BadRequestException.class);

        sync.configure(false, url, null);
        assertThat(sync.status().removalUnfinished()).isTrue();
        sync.configure(true, url, null);
        assertThat(sync.status().removalUnfinished()).isFalse();
    }

    @Test
    void aRemovalThatFinishesLeavesNothingUnfinished() {
        sync.signedIn(url, "pbk_x", "a@b.test");
        sync.confirm("a@b.test");
        sync.syncNow();
        namesStatus = 500;
        assertThatThrownBy(sync::removeCloudCopy).isInstanceOf(BadRequestException.class);
        namesStatus = 200;

        sync.removeCloudCopy();
        sync.signedIn(url, "pbk_y", "a@b.test");

        assertThat(sync.status().removalUnfinished()).isFalse();
        assertThat(jdbc.sql("select count(*) from sync_sent").query(Long.class).single())
                .as("what was sent is gone, so nothing of it is remembered").isZero();
    }

    /** No "Sign in" button shows while a sign-in's token is kept, so the message says to sign out first. */
    @Test
    void aRemovalTheCloudNoLongerAcceptsSaysHowToGoOn() {
        sync.signedIn(url, "pbk_x", "a@b.test");
        sync.confirm("a@b.test");
        sync.syncNow();
        namesStatus = 401;

        assertThatThrownBy(sync::removeCloudCopy).hasMessageContaining("Choose Sign out, sign in again");

        sync.signOut();
        sync.signedIn(url, "pbk_y", "a@b.test");
        namesStatus = 200;
        sync.removeCloudCopy();
        assertThat(sync.status().hasToken()).isFalse();
    }

    /** A proxy or a network sign-in page says 200 with a page of its own: the removal stops there and says why. */
    @ParameterizedTest
    @ValueSource(strings = {"<html>Sign in to this network</html>", "", "null", "{}", "[]", "{\"status\":\"ok\"}"})
    void aRemovalAnsweredByAnotherPageStopsAndSaysWhy(String answer) {
        sync.configure(true, url, "pbk_x");
        sync.syncNow();
        strangePath = "/api/sync/remove-names";
        strangeAnswer = answer;

        assertStopsForAnAnswerThatCannotBeRead();
    }

    @Test
    void soDoesOneAnsweredThatWayWhileTheChatsAreBeingRemoved() {
        sync.configure(true, url, "pbk_x");
        sync.syncNow();
        strangePath = "/api/sync/remove-made";

        assertStopsForAnAnswerThatCannotBeRead();
    }

    private void assertStopsForAnAnswerThatCannotBeRead() {
        String why = "The cloud's answer could not be read. A proxy or a network sign-in page may be in the way. "
                + "Sync is now off, so nothing is uploaded again. Choose Remove the cloud copy to try again.";

        assertThatThrownBy(sync::removeCloudCopy).isInstanceOf(BadRequestException.class).hasMessage(why);

        assertThat(sync.status().lastError()).isEqualTo(why);
        assertThat(sync.status().enabled()).isFalse();
        assertThat(sync.status().hasToken()).as("kept, to try again").isTrue();
    }

    @Test
    void anUploadAnsweredByAnotherPageSaysSoAndIsTriedAgain() {
        sync.configure(true, url, "pbk_x");
        strangePath = "/api/sync";

        sync.syncNow();

        assertThat(sync.status().lastError()).isEqualTo("The cloud's answer could not be read. A proxy or a network "
                + "sign-in page may be in the way. It will be tried again.");
        assertThat(sync.status().enabled()).isTrue();
        assertThat(sync.status().pending()).as("nothing counted as sent").isPositive();
    }

    /** While it is syncing, "slow down" still says the rest follows by itself. */
    @Test
    void anUploadAskedToSlowDownSaysTheRestGoesNextTime() {
        sync.configure(true, url, "pbk_x");
        receivingStatus = 429;

        sync.syncNow();

        assertThat(sync.status().lastError()).isEqualTo("The cloud asked to slow down. The rest goes next time.");
    }

    /** Sync reads every chat, so it is paused with the other such jobs after a restart loop (RestartLoop). */
    @Test
    void afterARestartLoopSyncWaitsToBeAskedFor(@TempDir Path dir) throws IOException {
        sync.configure(true, url, "pbk_x");
        var paused = new SyncService(jdbc, RestartLoops.paused(dir));

        paused.onTheClock();
        assertThat(requests).as("its own clock").isEmpty();

        paused.syncNow();
        assertThat(requests).as("asked for by hand").anyMatch(r -> r.contains("stays here"));
    }

    /** Hidden from AI tools after the run listed what to send, before it read it: it stays here all the same. */
    @Test
    void whatIsHiddenWhileASyncRunsIsNotSent() {
        postJson("/api/prompts", java.util.Map.of("workspace", "quiet-hidden", "prompt", "in a workspace to hide",
                "response", "a"));
        postJson("/api/prompts", java.util.Map.of("workspace", "quiet", "prompt", "a chat to hide", "response", "a"));
        whileAsked = () -> {
            jdbc.sql("update prompt_entry set ai_hidden_at = now() where prompt = 'a chat to hide'").update();
            jdbc.sql("update workspace set ai_hidden_at = now() where name = 'quiet-hidden'").update();
        };
        sync.configure(true, url, "pbk_x");

        sync.syncNow();

        assertThat(requests).anyMatch(r -> r.contains("stays here"));
        assertThat(requests).noneMatch(r -> r.contains("a chat to hide") || r.contains("in a workspace to hide"));
    }

    @Test
    void turningOffStopsARunningUploadBeforeItsNextBatch() throws Exception {
        sync.configure(true, url, "pbk_x");

        assertStopsTheUpload(() -> sync.configure(false, url, null));
    }

    @Test
    void signingOutStopsARunningUploadBeforeItsNextBatch() throws Exception {
        sync.signedIn(url, "pbk_x", "a@b.test");
        sync.confirm("a@b.test");

        assertStopsTheUpload(sync::signOut);
    }

    @Test
    void removingTheCloudCopyStopsARunningUploadBeforeItsNextBatch() throws Exception {
        sync.configure(true, url, "pbk_x");

        assertStopsTheUpload(sync::removeCloudCopy);
    }

    /** With two batches to send, {@code stop} is pressed while the first is on its way: the second is never sent. */
    private void assertStopsTheUpload(Runnable stop) throws Exception {
        for (int i = 0; i < 60; i++) {
            postJson("/api/prompts", java.util.Map.of("workspace", "quiet", "prompt", "chat " + i, "response", "a"));
        }
        var arrived = new CountDownLatch(1);
        var answer = new CountDownLatch(1);
        whileReceiving = () -> {
            arrived.countDown();
            try {
                answer.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        var upload = new Thread(sync::syncNow);
        var stopper = new Thread(stop);
        upload.start();
        assertThat(arrived.await(20, TimeUnit.SECONDS)).isTrue();
        stopper.start();
        long until = System.currentTimeMillis() + 10_000;
        while (stopper.getState() != Thread.State.BLOCKED && System.currentTimeMillis() < until) {
            Thread.sleep(10);
        }
        answer.countDown();
        upload.join(20_000);
        stopper.join(20_000);

        assertThat(upload.isAlive() || stopper.isAlive()).isFalse();
        assertThat(requests).filteredOn(r -> r.startsWith("POST /api/sync [")).hasSize(1);
        assertThat(sync.status().enabled()).isFalse();
    }

    /** The HTTP client's complaint about a bad header value quotes it, and complaints are logged. */
    @Test
    void aTokenOfAnotherShapeIsRefusedWithoutQuotingIt() {
        for (String bad : new String[] {"pbk_part1\npbk_part2", "pbk_part1\u00e9", "part1 part2", ""}) {
            assertThatThrownBy(() -> sync.signedIn(url, bad, "a@b.test")).isInstanceOf(BadRequestException.class)
                    .hasMessageNotContaining("part1");
        }
        assertThatThrownBy(() -> sync.configure(true, url, "pbk_part1\npbk_part2"))
                .isInstanceOf(BadRequestException.class).hasMessageNotContaining("part1");
        assertThat(sync.status().hasToken()).isFalse();
    }

    @Test
    void aSignInAnsweredWithSomethingElseThanATokenFails() {
        givenToken = "pbk_part1\\npbk_part2";
        var signIn = new SyncSignIn(sync, url);
        String page = signIn.start("localhost", 1);
        String state = page.substring(page.indexOf("&state=") + 7, page.indexOf("&host="));

        assertThat(signIn.finish("code", state)).isFalse();
        assertThat(sync.status().hasToken()).isFalse();
    }

    @Test
    void aChatTooLargeToSendIsNamedAndTheRestGoes() {
        String big = "quiet-big-" + "x".repeat(7 * 1024 * 1024);
        jdbc.sql("insert into workspace(name) values ('quiet') on conflict do nothing").update();
        jdbc.sql("""
                insert into prompt_entry(workspace_id, prompt, response, content_hash)
                select id, ?, 'a', encode(sha256(convert_to(?, 'UTF8')), 'hex') from workspace where name = 'quiet'""")
                .params(big, big).update();
        sync.configure(true, url, "pbk_x");

        sync.syncNow();

        assertThat(sync.status().lastError()).isEqualTo("A chat in \"quiet\" is too large to sync.");
        assertThat(requests).anyMatch(r -> r.contains("stays here"));
        assertThat(requests).noneMatch(r -> r.contains("quiet-big-"));
    }
}
