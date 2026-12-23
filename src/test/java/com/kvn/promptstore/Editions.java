package com.kvn.promptstore;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Properties;

/** Where each edition's database migrations come from, read from the settings the app itself runs with. */
public final class Editions {

    private Editions() {
    }

    /** The desktop app's: {@code spring.flyway.locations} of application.properties. */
    public static String[] desktop() {
        return locations("/application.properties");
    }

    /** The cloud edition's: {@code spring.flyway.locations} of application-cloud.properties. */
    public static String[] cloud() {
        return locations("/application-cloud.properties");
    }

    private static String[] locations(String file) {
        Properties settings = new Properties();
        try (var in = Editions.class.getResourceAsStream(file)) {
            settings.load(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return settings.getProperty("spring.flyway.locations").split(",");
    }
}
