package com.kvn.promptstore.tagging;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Manage tags: list them, rename (or merge) and delete one everywhere. */
@RestController
@RequestMapping("/api/tags")
class TagController {

    private final TagManager tags;

    TagController(TagManager tags) {
        this.tags = tags;
    }

    /** Every tag in use, with how many chats and notes have it, the most used first. */
    @GetMapping
    List<TagManager.TagUse> list() {
        return tags.list();
    }

    /** Renames a tag in every chat and note; renamed onto a tag in use, the two become one. */
    @PostMapping("/rename")
    TagManager.TagChange rename(@RequestBody RenameRequest request) {
        return tags.rename(request.from(), request.to());
    }

    /** Takes a tag off every chat and note; they stay. */
    @PostMapping("/delete")
    TagManager.TagChange delete(@RequestBody DeleteRequest request) {
        return tags.delete(request.tag());
    }

    record RenameRequest(String from, String to) {
    }

    record DeleteRequest(String tag) {
    }
}
