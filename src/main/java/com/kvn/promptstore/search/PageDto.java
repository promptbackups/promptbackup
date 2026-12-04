package com.kvn.promptstore.search;

import java.util.List;

/** Spring-Data-Page-shaped JSON for plain listings ({@code GET /api/prompts}). */
public record PageDto<T>(List<T> content, long totalElements, int totalPages, int number, int size, boolean first,
        boolean last) {

    public static <T> PageDto<T> of(PageResult<T> page) {
        int totalPages = page.size() == 0 ? 0 : (int) Math.ceil((double) page.total() / page.size());
        return new PageDto<>(page.items(), page.total(), totalPages, page.page(), page.size(), page.page() == 0,
                page.page() >= totalPages - 1);
    }
}
