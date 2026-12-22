package com.wyn.expensetracker;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** All the listed transactions with one shop or person, so they can be sorted with one decision. */
record Shop(String key, List<Expense> rows) {

    /**
     * Groups the rows by who they were with, the most frequent first. Money in is kept apart from
     * money out. A card payment that doesn't say where gets a line of its own.
     */
    static List<Shop> group(Collection<Expense> rows) {
        Map<Object, Shop> shops = new LinkedHashMap<>();
        for (Expense e : rows) {
            String key = PayeeNames.key(e.getDescription());
            String who = key.isEmpty() && e.getDescription() != null ? e.getDescription().trim() : key;
            boolean unknown = who.isEmpty() || key.isEmpty() && UnusualFinder.NAMELESS.matcher(who).matches();
            Object group = unknown ? new Object() : List.of(who, e.isIncome());
            shops.computeIfAbsent(group, g -> new Shop(key, new ArrayList<>())).rows.add(e);
        }
        List<Shop> sorted = new ArrayList<>(shops.values());
        sorted.forEach(s -> s.rows.sort(Comparator.comparing(Expense::getDate).reversed()));
        sorted.sort(Comparator.comparingInt((Shop s) -> s.rows.size()).reversed()
            .thenComparing(s -> s.latest().getDate(), Comparator.reverseOrder()));
        return sorted;
    }

    Expense latest() { return rows.get(0); }

    /** The category they all have, or null when they differ. */
    String category() {
        String first = latest().getCategory();
        return rows.stream().allMatch(e -> first.equals(e.getCategory())) ? first : null;
    }

    /** The ones whose category can be changed here: a planned payment gets its category from its series. */
    List<Expense> editable() { return rows.stream().filter(e -> e.getRecurringId() == null).toList(); }
}
