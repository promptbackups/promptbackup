package com.kvn.promptstore.prompt;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.kvn.promptstore.search.TextSearchSql;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.ConflictException;
import com.kvn.promptstore.web.NotFoundException;

/**
 * Starred chats in an order of one's own. {@code star_rank} is a starred chat's place in the Starred list, lowest
 * first: a new star goes on top ({@link #NEW_PLACE}); a move numbers the starred chats 1, 2, 3 ... again in the new
 * order, writing only the places that change. Stars without a place (from before there were places) follow the placed
 * ones, newest star first, and get one at the first move. Taking a star off keeps the place, so a star given back after
 * a slip returns to where it was. The order is one for every workspace: the Starred list of a workspace shows its own
 * chats in it.
 */
@Service
public class StarOrder {

    /** SQL for the place of a new star: above every starred chat. */
    public static final String NEW_PLACE =
            "(select coalesce(min(star_rank), 0) - 1 from prompt_entry where starred_at is not null)";

    /** Where a move takes the chat in its list. */
    enum Move {
        UP, DOWN, TOP, BOTTOM;

        static Move from(String value) {
            if (value != null) {
                try {
                    return valueOf(value.strip().toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException e) {
                    // the message below
                }
            }
            throw new BadRequestException("Unknown move \"" + value + "\" (use up, down, top or bottom)");
        }
    }

    /** The chat's place after the move in the list it moved in (1 = the top), and how many starred chats it holds. */
    public record Place(long id, int position, int total) {
    }

    private record Starred(long id, long workspaceId) {
    }

    private final JdbcClient jdbc;

    StarOrder(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Moves a starred chat up, down, to the top or to the bottom of the Starred list of workspace {@code workspaceId}
     * (the list on screen) or, when null, of every workspace. A move passes the chats of that list only: in one
     * workspace the chat goes just above (or below) its neighbour there, and the chats of the other workspaces keep
     * their places. At an end, a move that way changes nothing.
     */
    @Transactional
    public Place move(long id, String to, Long workspaceId) {
        Move move = Move.from(to);
        long home = jdbc.sql("select workspace_id from prompt_entry where id = ?").param(id).query(Long.class)
                .optional().orElseThrow(() -> new NotFoundException(
                        "Prompt #" + id + " doesn't exist; it may have been deleted"));
        if (workspaceId != null && workspaceId != home) {
            throw new BadRequestException("Prompt #" + id + " is in another workspace: move it in the Starred list"
                    + " of its own workspace or of every workspace");
        }
        List<Starred> starred = jdbc.sql("select p.id, p.workspace_id from prompt_entry p"
                        + " where p.starred_at is not null order by " + TextSearchSql.starOrder("p")
                        + ", p.created_at desc, p.id desc for update")
                .query((rs, n) -> new Starred(rs.getLong("id"), rs.getLong("workspace_id"))).list();
        List<Long> list = starred.stream().filter(s -> workspaceId == null || s.workspaceId() == workspaceId)
                .map(Starred::id).toList();
        int at = list.indexOf(id);
        if (at < 0) {
            throw new ConflictException(
                    "Prompt #" + id + " isn't starred: star it first to give it a place in the Starred list");
        }
        int target = switch (move) {
            case UP -> Math.max(at - 1, 0);
            case DOWN -> Math.min(at + 1, list.size() - 1);
            case TOP -> 0;
            case BOTTOM -> list.size() - 1;
        };
        if (target != at) {
            long neighbour = list.get(target); // the chat it goes just above (moving up) or below (moving down)
            List<Long> order = new ArrayList<>(starred.stream().map(Starred::id).toList());
            order.remove(Long.valueOf(id));
            int index = order.indexOf(neighbour);
            order.add(target < at ? index : index + 1, id);
            place(order);
        }
        return new Place(id, target + 1, list.size());
    }

    /** Numbers the starred chats 1, 2, 3 ... in this order, writing only the places that change. */
    private void place(List<Long> order) {
        jdbc.sql("""
                update prompt_entry p set star_rank = v.place
                from unnest(cast(? as bigint[])) with ordinality as v(id, place)
                where p.id = v.id and p.star_rank is distinct from v.place""")
                .param(order.toArray(Long[]::new)).update();
    }
}
