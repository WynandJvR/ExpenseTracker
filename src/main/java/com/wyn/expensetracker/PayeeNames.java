package com.wyn.expensetracker;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What the user calls a shop or person, instead of the bank's text for it. Only for showing: the
 * bank's own description stays on the transaction, because imports and Check-up compare it.
 */
final class PayeeNames {
    static final int MAX_LENGTH = 60;

    /** Tables ask for the same descriptions over and over. */
    private static final Map<String, String> KEYS = new ConcurrentHashMap<>();
    private static final int MAX_REMEMBERED = 20_000;

    private final Map<String, String> names = new LinkedHashMap<>();

    /** The same for every transaction at one shop, or "" when the description doesn't say who it was. */
    static String key(String description) {
        if (description == null || description.isBlank()) return "";
        String known = KEYS.get(description);
        if (known != null) return known;
        if (KEYS.size() >= MAX_REMEMBERED) KEYS.clear();
        String keyword = TransactionActions.learnableKeyword(description);
        String key = keyword == null ? "" : MerchantNames.normalizeDescription(keyword).toLowerCase(Locale.ROOT);
        KEYS.put(description, key);
        return key;
    }

    /** The user's name for whoever this description is about, or null. */
    String nameFor(String description) { return names.isEmpty() ? null : names.get(key(description)); }

    /** Remembers a name, or forgets it when blank. */
    void set(String key, String name) {
        if (name == null || name.isBlank()) names.remove(key);
        else names.put(key, name.trim());
    }

    Map<String, String> all() { return names; }

    void loadFrom(Map<String, String> saved) {
        names.clear();
        saved.forEach(this::set);
    }
}
