package com.kvn.promptstore.secret;

import java.time.Instant;

/**
 * A key or password found in a saved chat, as the list shows it: never the value itself, only its kind, a few of its
 * characters ({@code hint}), its {@code length}, the text around it and the start of the question, both with every
 * secret masked. {@code field} says whether it is in the question ("prompt") or the answer ("response");
 * {@code replacement} is the note the value becomes when blanked out. {@code copiesMasked} says, on the desktop,
 * whether Sync to cloud will then mask the value's other copies ({@link BlankedMask#keeps}).
 */
public record SecretItem(long id, long promptId, String field, String kind, String label, String replacement,
        String hint, int length,
        String before, String after, String question, long workspaceId, String workspace, Instant createdAt,
        String model, String source, boolean copiesMasked) {
}
