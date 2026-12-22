package com.wyn.expensetracker;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Finds single transactions worth a second look: charged twice, a jump in price, penalties, and out-of-character amounts. */
final class UnusualFinder {
    /** Fees that only happen when something went wrong. */
    private static final Pattern PENALTY = Pattern.compile(
        "\\b(unpaid|dishonou?red|penalty|late (payment|fee)|arrears|returned (debit|payment)|declined)\\b",
        Pattern.CASE_INSENSITIVE);
    /** Earlier payments of a similar size that make a big one normal for that merchant. */
    private static final int FAMILIAR_AFTER = 2;

    /** Categories that hold all sorts of things, so they have no usual amount. */
    private static final Set<String> MIXED = Set.of(TransactionClassifier.UNCATEGORIZED, TransactionClassifier.PAYMENTS, TransactionClassifier.DEBIT_ORDERS);
    private static final java.util.regex.Pattern NAMELESS = java.util.regex.Pattern.compile("(?i)(card|pos) purchase|card payment");
    /** At the start of the first statement every debit order looks new. */
    private static final int SETTLING_IN_DAYS = 62;
    /** Times the average transaction. */
    private static final double LARGE = 4;
    /** This many times the most ever paid to someone is worth a look, from this amount. */
    private static final double LEAP = 5, MIN_LEAP = 200;

    private UnusualFinder() {}

    /**
     * Unusual transactions from {@code since} on, newest first, each listed once with its main reason.
     *
     * @param ledger    the whole ledger: what's normal is judged against all of it
     * @param repeating the subscriptions in it: their charges aren't odd for being large, and only they have a "price"
     */
    static List<Anomaly> find(Collection<Expense> ledger, List<Subscription> repeating, LocalDate since, String symbol, CurrencyManager cm,
                              SharedState.RecurringCoverage coverage) {
        AnomalyDetector.Ledger prepared = AnomalyDetector.prepare(new ArrayList<>(ledger), cm, coverage);
        Map<Expense, Anomaly> found = new IdentityHashMap<>();
        double average = prepared.active().stream().mapToDouble(e -> cm.toBase(e.getAmount(), e.getCurrency())).average().orElse(0);
        for (Anomaly a : AnomalyDetector.transactionsSince(prepared, since, symbol, cm)) {
            // "More than usual" means nothing in a mixed bag of a category, and a year of slightly big shops is no help either.
            if (a.getType() == Anomaly.AnomalyType.AMOUNT_OUTLIER && MIXED.contains(a.getExpense().getCategory())) continue;
            if (isAboutSize(a) && cm.toBase(a.getExpense().getAmount(), a.getExpense().getCurrency()) < average * LARGE) continue;
            keepStronger(found, a);
        }

        // A big payment isn't odd where payments of that size are normal: rent, a full tank, school fees.
        Map<Expense, List<Expense>> merchantOf = new IdentityHashMap<>();
        for (List<Expense> group : prepared.merchants()) for (Expense e : group) merchantOf.put(e, group);
        Map<Expense, Subscription> subscriptionOf = new IdentityHashMap<>();
        for (Subscription s : repeating) for (Expense e : s.charges()) subscriptionOf.put(e, s);
        found.values().removeIf(a -> {
            Expense e = a.getExpense();
            List<Expense> group = merchantOf.get(e);
            if (isAboutSize(a)) return isSettled(subscriptionOf.get(e)) || isFamiliar(e, group, cm);
            return a.getType() == Anomaly.AnomalyType.PRICE_CHANGE
                && (!a.isIncrease() || !prepared.coverage().repricedImports.containsKey(e) && !hasOnePrice(e, group, subscriptionOf));
        });

        LocalDate start = prepared.active().stream().map(Expense::getDate).min(Comparator.naturalOrder()).orElse(since);
        for (List<Expense> group : prepared.merchants()) {
            for (int i = 0; i < group.size(); i++) {
                Expense e = group.get(i);
                if (e.getDate().isBefore(since) || prepared.coverage().coveringImports.contains(e)) continue;
                if (isFirstDebitOrder(group, i) && !subscriptionOf.containsKey(e) && e.getDate().isAfter(start.plusDays(SETTLING_IN_DAYS))) {
                    keepStronger(found, new Anomaly(Anomaly.AnomalyType.NEW_DEBIT_ORDER, "New debit order: " + e.getDescription(), e, e.getDate(), 0.8)
                        .because("The first debit order from this company. If you don't recognise it, ask your bank to dispute it"));
                }
                double before = group.subList(0, i).stream().mapToDouble(x -> cm.toBase(x.getAmount(), x.getCurrency())).max().orElse(0);
                double now = cm.toBase(e.getAmount(), e.getCurrency());
                if (i >= 2 && now >= Math.max(MIN_LEAP, before * LEAP) && !subscriptionOf.containsKey(e)) {
                    keepStronger(found, new Anomaly(Anomaly.AnomalyType.AMOUNT_OUTLIER, "Far more than before: " + e.getDescription(), e, e.getDate(), 0.8)
                        .because("You had never paid them more than " + UIUtils.fmt(before, symbol) + " before"));
                }
            }
        }

        for (Expense e : prepared.active()) {
            if (e.getRecurringId() != null || e.getDate().isBefore(since) || e.getDescription() == null
                || !PENALTY.matcher(e.getDescription()).find()) continue;
            keepStronger(found, new Anomaly(Anomaly.AnomalyType.PENALTY_FEE, "Penalty fee: " + e.getDescription(), e, e.getDate(), 0.7)
                .because("A penalty: something bounced, was declined or was paid late"));
        }
        // The first payment to someone new, when it's also a large one, is the kind to be sure about.
        for (Anomaly a : new ArrayList<>(found.values())) {
            List<Expense> group = merchantOf.get(a.getExpense());
            if (isAboutSize(a) && group != null && group.get(0) == a.getExpense()
                && !NAMELESS.matcher(a.getExpense().getDescription().trim()).matches()) a.because(a.getReason() + ", and the first time you paid them");
        }
        for (Anomaly a : found.values()) {
            String d = a.getExpense().getDescription();
            if (isAboutSize(a) && d != null && NAMELESS.matcher(d.trim()).matches()) a.because(a.getReason() + ". The statement doesn't say who was paid");
        }
        List<Anomaly> newestFirst = new ArrayList<>(found.values());
        newestFirst.sort(Comparator.comparing(Anomaly::getDate).reversed()
            .thenComparing(Comparator.comparingDouble(Anomaly::getSeverity).reversed()));
        return newestFirst;
    }

    private static boolean isFirstDebitOrder(List<Expense> merchant, int i) {
        String d = merchant.get(i).getDescription();
        // DebiCheck ones were approved with the bank beforehand.
        return MerchantNames.isDebitOrder(d) && !PENALTY.matcher(d).find() && !d.toLowerCase(java.util.Locale.ROOT).contains("debicheck")
            && merchant.subList(0, i).stream().noneMatch(x -> MerchantNames.isDebitOrder(x.getDescription()));
    }

    private static boolean isAboutSize(Anomaly a) {
        return a.getType() == Anomaly.AnomalyType.LARGE_TRANSACTION || a.getType() == Anomaly.AnomalyType.AMOUNT_OUTLIER;
    }

    /** Two or three charges that differ may still be separate big purchases. */
    private static boolean isSettled(Subscription s) { return s != null && (!s.varies() || s.charges().size() >= 4); }

    /** Whether the merchant normally charges one price: two lunches that happened to cost the same don't make one. */
    private static boolean hasOnePrice(Expense e, List<Expense> merchant, Map<Expense, Subscription> subscriptionOf) {
        Subscription own = subscriptionOf.get(e);
        if (own != null) return !own.varies();
        // A jump too big to belong to the subscription, where nothing else is ever bought.
        return merchant != null && merchant.stream()
            .filter(x -> x != e && MerchantNames.samePayment(x.getDescription(), e.getDescription()))
            .allMatch(x -> subscriptionOf.containsKey(x) && !subscriptionOf.get(x).varies());
    }

    private static boolean isFamiliar(Expense e, List<Expense> merchant, CurrencyManager cm) {
        if (merchant == null) return false;
        double amount = cm.toBase(e.getAmount(), e.getCurrency());
        return merchant.stream().filter(x -> x != e && !x.getDate().isAfter(e.getDate()))
            .filter(x -> cm.toBase(x.getAmount(), x.getCurrency()) >= amount * 0.6).count() >= FAMILIAR_AFTER;
    }

    private static void keepStronger(Map<Expense, Anomaly> found, Anomaly a) {
        Anomaly had = found.get(a.getExpense());
        if (had == null || rank(a) > rank(had)) found.put(a.getExpense(), a);
    }

    /** Specific reasons say more than "it's a lot". */
    private static int rank(Anomaly a) {
        return switch (a.getType()) {
            case DUPLICATE_CHARGE -> 4;
            case PRICE_CHANGE -> 3;
            case PENALTY_FEE, NEW_DEBIT_ORDER -> 2;
            case AMOUNT_OUTLIER -> 1;
            default -> 0;
        };
    }
}
