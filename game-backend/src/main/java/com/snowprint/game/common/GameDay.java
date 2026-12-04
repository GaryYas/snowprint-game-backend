package com.snowprint.game.common;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/** The game day is the UTC calendar date: limits and scores reset at UTC midnight. */
public final class GameDay {

    private GameDay() {
    }

    /**
     * Returns the game day of an instant.
     *
     * @param instant a point in time
     * @return its UTC calendar date
     */
    public static LocalDate of(Instant instant) {
        return LocalDate.ofInstant(instant, ZoneOffset.UTC);
    }

    /**
     * Returns when a game day ends.
     *
     * @param day a game day
     * @return the first instant after the day (the next UTC midnight)
     */
    public static Instant endOf(LocalDate day) {
        return day.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC);
    }

    /**
     * Converts an instant for use as a {@code TIMESTAMPTZ} SQL parameter.
     *
     * @param instant a point in time
     * @return the same instant as an {@link OffsetDateTime} in UTC
     */
    public static OffsetDateTime toTimestamp(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
