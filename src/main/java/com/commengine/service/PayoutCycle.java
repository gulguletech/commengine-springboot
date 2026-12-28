package com.commengine.service;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** 1st–15th or 16th–end of month, India time. */
public record PayoutCycle(LocalDate first, LocalDate last) {
    public static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");

    public static PayoutCycle of(LocalDate d) {
        return d.getDayOfMonth() <= 15
                ? new PayoutCycle(d.withDayOfMonth(1), d.withDayOfMonth(15))
                : new PayoutCycle(d.withDayOfMonth(16), d.withDayOfMonth(d.lengthOfMonth()));
    }
    public static PayoutCycle current() { return of(LocalDate.now(ZONE)); }
    public PayoutCycle previous() { return of(first.minusDays(1)); }
    public Instant from() { return first.atStartOfDay(ZONE).toInstant(); }
    public Instant to() { return last.plusDays(1).atStartOfDay(ZONE).toInstant(); }
    public String key() { return first.toString(); }
    public String label() {
        return first.getDayOfMonth() + "–" + last.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH));
    }
}
