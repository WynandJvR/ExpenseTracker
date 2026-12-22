package com.wyn.expensetracker;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

/**
 * What the Check-up screen shows: every repeating payment with what the user decided about it, and
 * the transactions that look out of place. The user's decisions are kept with the dismissed notes.
 */
record Checkup(List<Item> repeating, List<Anomaly> unusual, List<Expense> toQuery) {

    enum Status {
        /** Charged again after the user said they'd cancel it. */
        STILL_CHARGING,
        /** Not confirmed yet: may be forgotten. */
        REVIEW,
        /** The user is cancelling it; no charge since. */
        CANCELLING,
        /** Tracked on the Recurring screen. */
        KNOWN,
        /** An expected charge hasn't come. */
        STOPPED,
        /** The user said it isn't a subscription. */
        HIDDEN
    }

    record Item(Subscription payment, Status status, LocalDate cancelledOn) {}

    /** The tag on transactions the user wants to take up with the bank or shop. */
    static final String QUERY_TAG = "to query";
    /** How far back to look for unusual transactions. */
    static final int UNUSUAL_MONTHS = 12;
    /** A last charge can still be on its way when a subscription is cancelled. */
    private static final int CANCEL_GRACE_DAYS = 3;
    private static final String HIDE = "NOT_A_SUBSCRIPTION", CANCEL = "CANCELLING ";

    static Checkup of(Collection<Expense> ledger, Collection<RecurringExpense> tracked, Set<String> decisions,
                      String symbol, CurrencyManager cm, SharedState.RecurringCoverage coverage, LocalDate today, Function<Expense, String> accountOf) {
        List<Subscription> found = SubscriptionFinder.find(ledger, cm, today, accountOf);
        List<Item> items = new ArrayList<>();
        for (Subscription s : found) items.add(decide(s, found, tracked, decisions, cm));

        List<Anomaly> unusual = UnusualFinder.find(ledger, found, newest(ledger, today).minusMonths(UNUSUAL_MONTHS), symbol, cm, coverage);
        unusual.removeIf(a -> decisions.contains(a.getDismissKey()) || a.getExpense().hasTag(QUERY_TAG));
        // A new price on a payment that's already up for review is shown there, not twice.
        Set<Expense> underReview = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Item i : items) {
            if (i.status() == Status.REVIEW || i.status() == Status.STILL_CHARGING) underReview.addAll(i.payment().charges());
        }
        unusual.removeIf(a -> a.getType() == Anomaly.AnomalyType.PRICE_CHANGE && underReview.contains(a.getExpense()));
        List<Expense> toQuery = ledger.stream().filter(e -> e.getRecurringId() == null && e.hasTag(QUERY_TAG)).toList();
        return new Checkup(items, unusual, toQuery);
    }

    /** The last date there is anything to look at: statements are often imported months later. */
    private static LocalDate newest(Collection<Expense> ledger, LocalDate today) {
        return ledger.stream().map(Expense::getDate).filter(d -> !d.isAfter(today)).max(Comparator.naturalOrder()).orElse(today);
    }

    List<Item> with(Status status) { return repeating.stream().filter(i -> i.status() == status).toList(); }

    /** How many things are waiting for the user. */
    int waiting() { return with(Status.STILL_CHARGING).size() + with(Status.REVIEW).size() + unusual.size(); }

    private static Item decide(Subscription s, List<Subscription> all, Collection<RecurringExpense> tracked,
                               Set<String> decisions, CurrencyManager cm) {
        LocalDate cancelled = null;
        boolean hidden = false;
        for (String decision : decisions) {
            String[] parts = decision.split("\\|", 4);
            if (parts.length < 4 || !isAbout(parts, s, cm)) continue;
            if (parts[0].equals(HIDE)) hidden = true;
            else if (parts[0].startsWith(CANCEL)) cancelled = parseDate(parts[0].substring(CANCEL.length()));
        }
        if (cancelled != null && s.latest().getDate().isAfter(cancelled.plusDays(CANCEL_GRACE_DAYS))) {
            return new Item(s, Status.STILL_CHARGING, cancelled);
        }
        if (hidden) return new Item(s, Status.HIDDEN, null);
        if (!s.active()) return new Item(s, Status.STOPPED, cancelled);
        if (cancelled != null) return new Item(s, Status.CANCELLING, cancelled);
        return new Item(s, isTracked(s, all, tracked, cm) ? Status.KNOWN : Status.REVIEW, null);
    }

    private static boolean isTracked(Subscription s, List<Subscription> all, Collection<RecurringExpense> tracked, CurrencyManager cm) {
        boolean onlyOne = all.stream().noneMatch(o -> o != s && o.active() && MerchantNames.sameMerchantKey(o.merchant(), s.merchant()));
        for (RecurringExpense r : tracked) {
            if (r.isIncome()) continue;
            double amount = cm.toBase(r.getAmount(), r.getCurrency());
            // "Rent" typed by hand against "RENT HUUR SMITH" from the bank: the amount and rhythm settle it.
            if (r.getFrequency() == s.frequency() && Math.abs(amount - s.price()) <= s.price() * 0.01
                && MerchantNames.shareWord(r.getDescription(), s.latest().getDescription())) return true;
            if (!MerchantNames.sameMerchant(r.getDescription(), s.latest().getDescription())) continue;
            // By name alone when there's no doubt; two services at one company are told apart by price.
            if (onlyOne || charged(s, amount, 0.15, cm)) return true;
        }
        return false;
    }

    // ------------------------------------------------------------ decisions

    static String hideKey(Subscription s) { return key(HIDE, s); }

    static String cancelKey(Subscription s, LocalDate on) { return key(CANCEL + on, s); }

    /** The decisions about this payment, to take them back. */
    static List<String> decisionsAbout(Subscription s, Collection<String> decisions, CurrencyManager cm) {
        return decisions.stream().filter(d -> {
            String[] parts = d.split("\\|", 4);
            return parts.length == 4 && isAbout(parts, s, cm);
        }).toList();
    }

    private static String key(String decision, Subscription s) {
        return decision + "|" + s.frequency() + "|" + String.format(Locale.ROOT, "%.2f", s.price()) + "|" + s.merchant();
    }

    /** By merchant, frequency and a price it has had, so it survives new charges, new prices and older statements. */
    private static boolean isAbout(String[] parts, Subscription s, CurrencyManager cm) {
        if (!parts[1].equals(s.frequency().name()) || !MerchantNames.sameMerchantKey(parts[3], s.merchant())) return false;
        try {
            return s.varies() || charged(s, Double.parseDouble(parts[2]), 0.02, cm);
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static boolean charged(Subscription s, double price, double tolerance, CurrencyManager cm) {
        return s.charges().stream().anyMatch(e -> Math.abs(cm.toBase(e.getAmount(), e.getCurrency()) - price) <= price * tolerance + 0.01);
    }

    private static LocalDate parseDate(String text) {
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
