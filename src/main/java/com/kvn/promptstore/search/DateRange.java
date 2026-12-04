package com.kvn.promptstore.search;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import com.kvn.promptstore.web.BadRequestException;

/**
 * Parses filter bounds. A plain date ({@code yyyy-MM-dd}) means the whole local day: {@code from} = start of that day,
 * {@code to} = start of the next day (exclusive), so "to = today" includes everything created today.
 * Anything else must be an ISO instant or offset date-time.
 */
public final class DateRange {

    private DateRange() {
    }

    public static Instant parseFrom(String value) {
        return parse(value, false);
    }

    public static Instant parseTo(String value) {
        return parse(value, true);
    }

    private static Instant parse(String value, boolean upper) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String v = value.strip();
        try {
            if (v.length() == 10) {
                LocalDate day = LocalDate.parse(v);
                return (upper ? day.plusDays(1) : day).atStartOfDay(ZoneId.systemDefault()).toInstant();
            }
            try {
                return Instant.parse(v);
            } catch (DateTimeParseException e) {
                return OffsetDateTime.parse(v).toInstant();
            }
        } catch (DateTimeParseException e) {
            throw new BadRequestException("Invalid date \"" + value + "\" (use yyyy-MM-dd or an ISO-8601 instant)");
        }
    }
}
