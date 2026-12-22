package com.kvn.promptstore.cloud;

import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** The account schema the current thread is working for. */
public final class Tenant {

    private static final Pattern SCHEMA = Pattern.compile("acct_[1-9][0-9]{0,18}");
    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private Tenant() {
    }

    public static Optional<String> current() {
        return Optional.ofNullable(CURRENT.get());
    }

    public static void run(String schema, Runnable work) {
        call(schema, () -> {
            work.run();
            return null;
        });
    }

    public static <T> T call(String schema, Supplier<T> work) {
        if (!SCHEMA.matcher(schema).matches()) {
            throw new IllegalArgumentException("Not an account schema: " + schema);
        }
        String before = CURRENT.get();
        CURRENT.set(schema);
        try {
            return work.get();
        } finally {
            if (before == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(before);
            }
        }
    }
}
