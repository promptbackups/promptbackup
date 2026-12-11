package com.kvn.promptstore.checklist;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;

/**
 * A tick on a checklist item of an answer, kept beside the answer (whose text is never changed): the item at
 * {@code position} (0 = the answer's first item) whose words have this {@link Checklists#key key}; done or not, since
 * {@code at}. {@code by} is the AI tool that ticked it, by its name (tick_checklist_item over MCP); null for its user's
 * own tick, and then left out of the stored JSON, so a user's tick reads as it always has. A tick that no longer names
 * its item (the answer was edited) counts for nothing.
 */
public record ChecklistTick(int position, String key, boolean done, Instant at,
        @JsonInclude(JsonInclude.Include.NON_NULL) String by) {

    /** Its user's own tick. */
    public ChecklistTick(int position, String key, boolean done, Instant at) {
        this(position, key, done, at, null);
    }
}
