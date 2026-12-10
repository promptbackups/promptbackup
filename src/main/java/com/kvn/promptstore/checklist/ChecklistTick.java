package com.kvn.promptstore.checklist;

import java.time.Instant;

/**
 * Its user's tick on a checklist item of an answer, kept beside the answer (whose text is never changed): the item at
 * {@code position} (0 = the answer's first item) whose words have this {@link Checklists#key key}; done or not, since
 * {@code at}. A tick that no longer names its item (the answer was edited) counts for nothing.
 */
public record ChecklistTick(int position, String key, boolean done, Instant at) {
}
