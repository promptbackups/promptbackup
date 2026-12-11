package com.kvn.promptstore.space;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.kvn.promptstore.support.Text;

/**
 * Space used, for Backup &amp; restore: what the chats, the notes, the stored files and Recently deleted take, and the
 * largest files with where each is used. It only reads; to free space its user deletes a chat or a note as always.
 */
@Service
public class SpaceService {

    /** How many of the largest files are listed. */
    public static final int LARGEST = 10;
    /** How many of the chats and notes showing a file are named; the rest are counted. */
    public static final int PLACES = 3;
    /** How much of a chat's name (or question) or a note's title is shown, in characters as people count them. */
    public static final int TITLE_CHARS = 80;

    private final SpaceRepository repository;

    SpaceService(SpaceRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public SpaceUsed spaceUsed() {
        List<SpaceRepository.StoredFile> files = repository.largest(LARGEST);
        List<String> ids = files.stream().map(SpaceRepository.StoredFile::id).toList();
        Map<String, SpaceRepository.Places> places = ids.isEmpty() ? Map.of()
                : repository.places(ids, PLACES, TITLE_CHARS);
        Set<String> deleted = ids.isEmpty() ? Set.of() : repository.inRecentlyDeleted(ids);
        List<SpaceUsed.File> largest = files.stream().map(f -> {
            SpaceRepository.Places used = places.get(f.id());
            List<SpaceUsed.Place> shown = used.shown().stream()
                    .map(p -> new SpaceUsed.Place(p.kind(), p.id(), Text.preview(p.title(), TITLE_CHARS))).toList();
            return new SpaceUsed.File(f.id(), f.filename(), f.contentType(), f.size(), f.createdAt(), shown,
                    used.total() - shown.size(), deleted.contains(f.id()));
        }).toList();
        return new SpaceUsed(repository.chats(), repository.notes(), repository.files(), repository.recentlyDeleted(),
                largest);
    }
}
