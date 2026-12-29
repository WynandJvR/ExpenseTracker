package com.wyn.expensetracker;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Locale;

/** The dates on show, both included; null on either side means no limit there. */
record Period(LocalDate from, LocalDate to) {
    static final Period ALL = new Period(null, null);

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter SHORT_MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH);

    /** The order the dates were picked in doesn't matter. */
    Period {
        if (from != null && to != null && from.isAfter(to)) {
            LocalDate later = from;
            from = to;
            to = later;
        }
    }

    static Period of(YearMonth month) { return months(month, month); }

    static Period year(int year) { return months(YearMonth.of(year, 1), YearMonth.of(year, 12)); }

    static Period months(YearMonth first, YearMonth last) { return new Period(first.atDay(1), last.atEndOfMonth()); }

    boolean contains(LocalDate date) {
        return (from == null || !date.isBefore(from)) && (to == null || !date.isAfter(to));
    }

    boolean contains(YearMonth month) { return contains(month.atDay(1)) && contains(month.atEndOfMonth()); }

    boolean overlaps(YearMonth month) {
        return (from == null || !month.atEndOfMonth().isBefore(from)) && (to == null || !month.atDay(1).isAfter(to));
    }

    boolean isAll() { return from == null && to == null; }

    /** The one calendar month this is, or null when it's anything else. */
    YearMonth month() {
        return from != null && to != null && equals(of(YearMonth.from(from))) ? YearMonth.from(from) : null;
    }

    boolean isWholeMonths() {
        return from != null && to != null && from.getDayOfMonth() == 1 && to.equals(YearMonth.from(to).atEndOfMonth());
    }

    private boolean isYear() { return isWholeMonths() && equals(year(from.getYear())); }

    /** The month to show where only one fits: the last one, though not one that is still to come. */
    YearMonth lastMonth(YearMonth now) {
        if (month() != null) return month();
        if (to != null && YearMonth.from(to).isBefore(now)) return YearMonth.from(to);
        return from != null && YearMonth.from(from).isAfter(now) ? YearMonth.from(from) : now;
    }

    boolean canStep() { return from != null && to != null; }

    /** The period of the same length right after this one, or before it with -1. */
    Period step(int by) {
        if (!canStep()) return this;
        if (isWholeMonths()) {
            long months = (ChronoUnit.MONTHS.between(from, to.plusDays(1))) * by;
            return months(YearMonth.from(from).plusMonths(months), YearMonth.from(to).plusMonths(months));
        }
        long days = (ChronoUnit.DAYS.between(from, to) + 1) * by;
        return new Period(from.plusDays(days), to.plusDays(days));
    }

    @Override
    public String toString() {
        if (isAll()) return "All time";
        if (from == null) return "Up to " + to.format(DAY);
        if (to == null) return "Since " + from.format(DAY);
        if (month() != null) return from.format(MONTH);
        if (isYear()) return String.valueOf(from.getYear());
        if (isWholeMonths()) return from.format(SHORT_MONTH) + " – " + to.format(SHORT_MONTH);
        return from.equals(to) ? from.format(DAY) : from.format(DAY) + " – " + to.format(DAY);
    }
}
