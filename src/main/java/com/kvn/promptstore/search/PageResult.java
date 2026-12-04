package com.kvn.promptstore.search;

import java.util.List;

/** One page of results; {@code tookMs} is the server-side search time. */
public record PageResult<T>(List<T> items, long total, int page, int size, long tookMs) {
}
