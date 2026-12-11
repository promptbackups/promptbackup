package com.kvn.promptstore.space;

import java.time.Instant;
import java.util.List;

/**
 * What takes up space on this computer: the chats' questions and answers, the notes, the stored files (images, video,
 * audio) and the chats in Recently deleted, each as how many and the bytes they take, and the largest files, the
 * biggest first, each with where it is used.
 */
public record SpaceUsed(Part chats, Part notes, Part files, Part recentlyDeleted, List<File> largest) {

    /** How many there are and the bytes they take. */
    public record Part(long count, long bytes) {
    }

    /**
     * A stored file: {@code id} its SHA-256 (its address is {@code /api/attachments/<id>}), its name, type, size in
     * bytes and when it was stored; {@code usedIn} the newest chats and notes that show it, {@code usedMore} how many
     * more do; {@code inRecentlyDeleted} whether a chat in Recently deleted shows it (it is kept for that chat). A file
     * nothing shows is removed by the nightly clean-up.
     */
    public record File(String id, String filename, String contentType, long size, Instant createdAt,
            List<Place> usedIn, long usedMore, boolean inRecentlyDeleted) {
    }

    /** A chat or a note that shows a file: {@code kind} "chat" or "note", its id and what it is called. */
    public record Place(String kind, long id, String title) {
    }
}
