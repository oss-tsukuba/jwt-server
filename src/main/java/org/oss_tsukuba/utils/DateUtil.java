package org.oss_tsukuba.utils;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Date;

public class DateUtil {

    /*
     * DateTimeFormatter is thread-safe, unlike SimpleDateFormat that
     * cannot be shared by the request threads.
     */
    private static final DateTimeFormatter FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    public static String format(Instant instant) {
        return FORMATTER.format(instant);
    }

    public static String format(Date date) {
        // java.sql.Date does not support toInstant()
        return format(Instant.ofEpochMilli(date.getTime()));
    }
}
