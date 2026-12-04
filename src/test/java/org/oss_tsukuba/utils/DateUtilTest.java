package org.oss_tsukuba.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Date;

import org.junit.jupiter.api.Test;

class DateUtilTest {

    private static Instant instant(int year, int month, int day, int hour, int minute, int second) {
        return LocalDateTime.of(year, month, day, hour, minute, second).atZone(ZoneId.systemDefault()).toInstant();
    }

    @Test
    void formatInstant() {
        assertEquals("2026-12-04 09:05:07", DateUtil.format(instant(2026, 12, 4, 9, 5, 7)));
    }

    @Test
    void yearAroundTheNewYear() {
        // the week-based year (YYYY) is different from the year in these dates
        assertEquals("2024-12-30 00:00:00", DateUtil.format(instant(2024, 12, 30, 0, 0, 0)));
        assertEquals("2027-01-01 23:59:59", DateUtil.format(instant(2027, 1, 1, 23, 59, 59)));
    }

    @Test
    void formatDate() {
        Instant instant = instant(2026, 1, 2, 3, 4, 5);

        assertEquals("2026-01-02 03:04:05", DateUtil.format(Date.from(instant)));
        // java.sql.Date does not support toInstant()
        assertEquals("2026-01-02 03:04:05", DateUtil.format(new java.sql.Date(instant.toEpochMilli())));
    }
}
