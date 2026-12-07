package com.kvn.promptstore.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Starred chats in an order of one's own (people ask for "Move up" and "Move down" on pinned chats): a new star goes
 * on top; a chat moves up, down, to the top or to the bottom of the Starred list, of its workspace or of every
 * workspace; its place stays through a second star, a slip (the star taken off and given back), Recently deleted and a
 * backup. Stars from before there were places follow the placed ones, newest star first.
 */
class StarOrderApiTest extends ApiTestSupport {

    private long chat(String workspace, String prompt) {
        return readLong(postJson("/api/prompts", Map.of("workspace", workspace, "prompt", prompt, "response", "r")),
                "$.id");
    }

    private void star(long... ids) {
        for (long id : ids) {
            assertThat(mvc.put().uri("/api/prompts/{id}/star", id).exchange()).hasStatusOk();
        }
    }

    private void unstar(long id) {
        assertThat(mvc.delete().uri("/api/prompts/{id}/star", id).exchange()).hasStatus(204);
    }

    private MvcTestResult move(long id, String to) {
        return move(id, to, null);
    }

    private MvcTestResult move(long id, String to, Long workspaceId) {
        Map<String, Object> body = new HashMap<>();
        body.put("to", to);
        if (workspaceId != null) {
            body.put("workspaceId", workspaceId);
        }
        return postJson("/api/prompts/" + id + "/star/move", body);
    }

    /** The ids of a list, in the order it shows them. */
    private List<Long> ids(String uri) {
        return ApiTestSupport.<Number>list(get(uri), "$.items[*].id").stream().map(Number::longValue).toList();
    }

    /** The Starred list (of every workspace, or as {@code more} narrows it), in the order it shows the chats. */
    private List<Long> starred(String more) {
        return ids("/api/prompts/search?starred=true&size=50" + more);
    }

    private long workspace(String name) {
        return jdbc.sql("select id from workspace where name = ?").param(name).query(Long.class).single();
    }

    /** A star as an older version left it: no place in the order, starred {@code daysAgo} days ago. */
    private void starFromBefore(long id, int daysAgo) {
        jdbc.sql("update prompt_entry set star_rank = null, starred_at = now() - cast(? as integer) * interval '1 day'"
                + " where id = ?").params(daysAgo, id).update();
    }

    @Test
    void aNewStarGoesOnTop() {
        long a = chat("alpha", "a");
        long b = chat("alpha", "b");
        long c = chat("alpha", "c");
        star(c, a, b);
        assertThat(starred("")).containsExactly(b, a, c);
    }

    @Test
    void aChatMovesUpDownToTheTopAndToTheBottom() {
        long a = chat("alpha", "a");
        long b = chat("alpha", "b");
        long c = chat("alpha", "c");
        long d = chat("alpha", "d");
        star(a, b, c, d); // d c b a

        MvcTestResult up = move(b, "up");
        assertThat(up).hasStatusOk();
        assertThat(readLong(up, "$.id")).isEqualTo(b);
        assertThat(readLong(up, "$.position")).isEqualTo(2);
        assertThat(readLong(up, "$.total")).isEqualTo(4);
        assertThat(starred("")).containsExactly(d, b, c, a);

        assertThat(readLong(move(d, "down"), "$.position")).isEqualTo(2);
        assertThat(starred("")).containsExactly(b, d, c, a);
        assertThat(readLong(move(a, "top"), "$.position")).isEqualTo(1);
        assertThat(starred("")).containsExactly(a, b, d, c);
        assertThat(readLong(move(b, "bottom"), "$.position")).isEqualTo(4);
        assertThat(starred("")).containsExactly(a, d, c, b);
    }

    @Test
    void atAnEndAMoveThatWayChangesNothing() {
        long a = chat("alpha", "a");
        long b = chat("alpha", "b");
        star(a, b); // b a
        assertThat(readLong(move(b, "up"), "$.position")).isEqualTo(1);
        assertThat(readLong(move(b, "top"), "$.position")).isEqualTo(1);
        assertThat(readLong(move(a, "down"), "$.position")).isEqualTo(2);
        assertThat(readLong(move(a, "bottom"), "$.position")).isEqualTo(2);
        assertThat(starred("")).containsExactly(b, a);
    }

    @Test
    void inOneWorkspaceAMovePassesOnlyItsOwnChats() {
        long a = chat("alpha", "a");
        long x = chat("beta", "x");
        long b = chat("alpha", "b");
        long y = chat("beta", "y");
        star(a, x, b, y); // y b x a
        long alpha = workspace("alpha");
        assertThat(starred("&workspaceId=" + alpha)).containsExactly(b, a);

        MvcTestResult moved = move(a, "up", alpha);
        assertThat(readLong(moved, "$.position")).isEqualTo(1);
        assertThat(readLong(moved, "$.total")).isEqualTo(2);
        assertThat(starred("&workspaceId=" + alpha)).containsExactly(a, b);
        // a went just above b; the chats of beta kept their places
        assertThat(starred("")).containsExactly(y, a, b, x);

        // in every workspace, up passes the chat above, whatever its workspace
        MvcTestResult everywhere = move(x, "up");
        assertThat(readLong(everywhere, "$.position")).isEqualTo(3);
        assertThat(readLong(everywhere, "$.total")).isEqualTo(4);
        assertThat(starred("")).containsExactly(y, a, x, b);
    }

    @Test
    void aSecondStarOrASlipKeepsThePlace() {
        long a = chat("alpha", "a");
        long b = chat("alpha", "b");
        long c = chat("alpha", "c");
        star(a, b, c); // c b a
        move(a, "top"); // a c b
        star(b); // starred again: nothing moves
        assertThat(starred("")).containsExactly(a, c, b);

        // the star taken off by mistake and given back: the chat comes back to its place, not to the top
        unstar(c);
        assertThat(starred("")).containsExactly(a, b);
        star(c);
        assertThat(starred("")).containsExactly(a, c, b);
    }

    @Test
    void movingIsNotAnEdit() {
        long a = chat("alpha", "a");
        long b = chat("alpha", "b");
        star(a, b);
        String updated = read(get("/api/prompts/{id}", a), "$.updatedAt");
        String starredAt = read(get("/api/prompts/{id}", a), "$.starredAt");
        move(a, "top");
        assertThat((String) read(get("/api/prompts/{id}", a), "$.updatedAt")).isEqualTo(updated);
        assertThat((String) read(get("/api/prompts/{id}", a), "$.starredAt")).isEqualTo(starredAt);
    }

    @Test
    void onlyAStarredChatHasAPlace() {
        long a = chat("alpha", "a");
        long b = chat("beta", "b");
        star(b);

        MvcTestResult notStarred = move(a, "up");
        assertThat(notStarred).hasStatus(409);
        assertThat((String) read(notStarred, "$.detail")).contains("#" + a).contains("star");
        assertThat(move(999, "up")).hasStatus(404);

        MvcTestResult unknown = move(b, "sideways");
        assertThat(unknown).hasStatus(400);
        assertThat((String) read(unknown, "$.detail")).contains("up, down, top or bottom");
        assertThat(postJson("/api/prompts/" + b + "/star/move", Map.of())).hasStatus(400);

        MvcTestResult elsewhere = move(b, "up", workspace("alpha"));
        assertThat(elsewhere).hasStatus(400);
        assertThat((String) read(elsewhere, "$.detail")).contains("#" + b);
    }

    @Test
    void theStarredListCanStillBeSortedOtherwiseAndSearched() {
        long a = chat("alpha", "kafka a");
        long b = chat("alpha", "kafka b");
        long c = chat("alpha", "spring c");
        star(b, a, c); // c a b
        move(b, "top"); // b c a
        assertThat(starred("")).containsExactly(b, c, a);
        assertThat(starred("&sort=newest")).containsExactly(c, b, a);
        assertThat(starred("&sort=oldest")).containsExactly(a, b, c);
        assertThat(starred("&sort=custom")).containsExactly(b, c, a);
        assertThat(starred("&q=kafka&sort=custom")).containsExactly(b, a);

        // in a list of every chat, your order puts the starred ones first
        long d = chat("alpha", "d");
        assertThat(ids("/api/prompts/search?sort=custom")).containsExactly(b, c, a, d);
        assertThat(ids("/api/prompts/search")).containsExactly(d, c, b, a);
    }

    @Test
    void starsFromBeforeFollowNewestStarFirstAndTakeAPlaceAtTheFirstMove() {
        long a = chat("alpha", "a");
        long b = chat("alpha", "b");
        long c = chat("alpha", "c");
        star(a, b, c);
        starFromBefore(a, 3);
        starFromBefore(b, 1);
        starFromBefore(c, 2);
        assertThat(starred("")).containsExactly(b, c, a);

        long d = chat("alpha", "d");
        star(d); // above the stars from before
        assertThat(starred("")).containsExactly(d, b, c, a);
        star(c); // starred again: nothing moves
        assertThat(starred("")).containsExactly(d, b, c, a);
        long e = chat("alpha", "e"); // never starred: after every starred chat in your order
        assertThat(ids("/api/prompts/search?sort=custom")).containsExactly(d, b, c, a, e);

        move(a, "up");
        assertThat(starred("")).containsExactly(d, b, a, c);
        assertThat(jdbc.sql("select count(*) from prompt_entry where starred_at is not null and star_rank is null")
                .query(Long.class).single()).isZero();
    }

    @Test
    void theOrderComesBackWithADeletedChat() {
        long a = chat("alpha", "a");
        long b = chat("alpha", "b");
        long c = chat("alpha", "c");
        star(a, b, c); // c b a
        move(a, "up"); // c a b
        assertThat(postJson("/api/prompts/bulk-delete", Map.of("ids", List.of(a)))).hasStatusOk();
        assertThat(starred("")).containsExactly(c, b);
        assertThat(postJson("/api/trash/restore", Map.of("ids", List.of(a)))).hasStatusOk();
        assertThat(starred("")).containsExactly(c, a, b);
    }

    @Test
    void aStarTakenOffLeavesTheStarredOnesFirstInYourOrder() {
        long a = chat("alpha", "a");
        long b = chat("alpha", "b");
        long c = chat("alpha", "c");
        star(a, b, c); // c b a
        move(a, "top"); // a c b
        unstar(c); // it keeps its place, for a star given back
        long d = chat("alpha", "d");
        assertThat(ids("/api/prompts/search?sort=custom")).containsExactly(a, b, d, c);
    }

    @Test
    void aDeletedChatRestoredOntoTheSameChatSavedAgainGivesItsPlace() {
        long a = chat("alpha", "a");
        long b = chat("alpha", "b");
        long c = chat("alpha", "c");
        star(a, b, c); // c b a
        move(a, "top"); // a c b
        assertThat(postJson("/api/prompts/bulk-delete", Map.of("ids", List.of(c)))).hasStatusOk();
        long again = chat("alpha", "c"); // the same question and answer, saved again: not starred
        assertThat(postJson("/api/trash/restore", Map.of("ids", List.of(c)))).hasStatusOk();
        assertThat(starred("")).containsExactly(a, again, b);
    }

    @Test
    void aBackupBringsItsOrderToTheSameChatsHereWithoutStars() {
        long a = chat("alpha", "a");
        long b = chat("alpha", "b");
        long c = chat("alpha", "c");
        star(a, b, c); // c b a
        move(a, "top"); // a c b
        byte[] export = mvc.get().uri("/api/backup/export").exchange().getResponse().getContentAsByteArray();

        move(b, "top"); // b a c here
        unstar(a);
        unstar(b);
        unstar(c);
        assertThat(mvc.post().uri("/api/backup/import").contentType("application/gzip").content(export).exchange())
                .hasStatusOk();
        assertThat(starred("")).containsExactly(a, c, b);
    }

    @Test
    void theOrderTravelsWithABackup() {
        long a = chat("alpha", "a");
        long b = chat("beta", "b");
        long c = chat("alpha", "c");
        star(a, b, c); // c b a
        move(a, "top"); // a c b
        byte[] export = mvc.get().uri("/api/backup/export").exchange().getResponse().getContentAsByteArray();

        jdbc.sql("TRUNCATE workspace, attachment RESTART IDENTITY CASCADE").update();
        assertThat(mvc.post().uri("/api/backup/import").contentType("application/gzip").content(export).exchange())
                .hasStatusOk();
        assertThat(ApiTestSupport.<String>list(get("/api/prompts/search?starred=true"), "$.items[*].promptPreview"))
                .containsExactly("a", "c", "b");
    }
}
