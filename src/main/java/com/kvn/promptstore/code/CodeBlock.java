package com.kvn.promptstore.code;

/** One whole code block: the code exactly as in the answer {@code promptId}, its {@code position} there (1 = first). */
public record CodeBlock(long id, long promptId, int position, String language, String code, int lines) {
}
