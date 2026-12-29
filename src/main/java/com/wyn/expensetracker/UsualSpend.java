package com.wyn.expensetracker;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * How a month compares with what the user usually spends, per category and in total. Worked out from
 * the transactions alone, so it needs no budgets. A month that isn't complete yet is compared with
 * the same days of earlier months.
 *
 * @param usual      by the same day of the month; {@code usualWhole} by the end of it
 * @param moved      categories paid on another day than usual, which the comparison leaves out
 */
record UsualSpend(Map<String, Double> now, Map<String, Double> usual, Map<String, Double> usualWhole, Set<String> moved,
                  double totalNow, double totalUsual) {
    /** Earlier months to look at, and how many of them are needed to call something usual. */
    private static final int MONTHS = 6, MIN_MONTHS = 3;
    /** Days into the month before there is anything to compare. */
    private static final int MIN_DAYS = 7;
    /** Differences below these shares of the category's and the month's usual spending are ordinary ups and downs. */
    private static final double MIN_CHANGE = 0.25, MIN_OF_TOTAL = 0.03;

    /** An account without anything new for this long isn't in use any more, so nothing waits for it. */
    private static final int IDLE_DAYS = 45;

    /** @return null when there's too little to go on */
    static UsualSpend of(SharedState state, YearMonth month, LocalDate today) {
        LocalDate first = null;
        for (Expense e : state.getExpenseList()) {
            if (e.getRecurringId() == null && (first == null || e.getDate().isBefore(first))) first = e.getDate();
        }
        LocalDate last = knownUntil(state, today);
        if (first == null || last == null || month.isAfter(YearMonth.from(last))) return null;
        boolean complete = month.isBefore(YearMonth.from(last)) || last.equals(month.atEndOfMonth());
        int upTo = complete ? 31 : last.getDayOfMonth();
        if (upTo < MIN_DAYS) return null;

        List<Map<String, Double>> before = new ArrayList<>(), whole = new ArrayList<>();
        for (int back = 1; back <= 12 && before.size() < MONTHS; back++) {
            YearMonth ym = month.minusMonths(back);
            // The first statement seldom starts on the 1st, and part of a month would make the usual look low.
            if (ym.atDay(3).isBefore(first)) break;
            List<Expense> items = state.expensesInMonth(ym);
            if (items.stream().allMatch(e -> e.getRecurringId() != null)) continue;
            before.add(spend(state, items, upTo));
            whole.add(spend(state, items, 31));
        }
        if (before.size() < MIN_MONTHS) return null;

        Map<String, Double> now = spend(state, state.expensesInMonth(month), upTo);
        Set<String> categories = new HashSet<>(now.keySet());
        whole.forEach(m -> categories.addAll(m.keySet()));
        Map<String, Double> usual = new HashMap<>(), usualWhole = new HashMap<>();
        Set<String> moved = new HashSet<>();
        for (String c : categories) {
            double soFar = middle(before, c), all = middle(whole, c), spent = now.getOrDefault(c, 0.0);
            usual.put(c, soFar);
            usualWhole.put(c, all);
            // Rent paid on the 1st instead of the 30th (or not yet) isn't more or less rent.
            boolean early = soFar < 0.1 * all && spent > 0 && spent <= (1 + MIN_CHANGE) * all;
            boolean late = spent < 0.1 * soFar && soFar >= 0.9 * all;
            if (!complete && (early || late)) moved.add(c);
        }
        before.forEach(m -> m.keySet().removeAll(moved));
        double total = now.entrySet().stream().filter(e -> !moved.contains(e.getKey())).mapToDouble(Map.Entry::getValue).sum();
        return new UsualSpend(now, usual, usualWhole, moved, total, median(before.stream().map(UsualSpend::sum).toList()));
    }

    /** An account with less than this share of recent spending isn't waited for: a savings account's fee isn't news. */
    private static final double MIN_SHARE = 0.1;
    private static final int OVERLAP_DAYS = 3;

    /** What came from one file: the account when the bank named it, the days it covers, and its transactions. */
    private static final class Import {
        String account;
        LocalDate from, to;
        final List<Expense> items = new ArrayList<>();
        double spent;

        boolean overlaps(Import o) { return from.isBefore(o.to.minusDays(OVERLAP_DAYS)) && o.from.isBefore(to.minusDays(OVERLAP_DAYS)); }

        long gap(Import o) {
            return Math.min(Math.abs(ChronoUnit.DAYS.between(to, o.from)), Math.abs(ChronoUnit.DAYS.between(o.to, from)));
        }
    }

    /**
     * Until when everything is in. With statements that's the end of the oldest latest one among the accounts
     * in use: a purchase typed in by hand, or another card's newer statement, says nothing about the rest.
     */
    static LocalDate knownUntil(SharedState state, LocalDate today) {
        LocalDate typed = null;
        Map<String, Import> imports = new HashMap<>();
        for (Expense e : state.getExpenseList()) {
            if (e.getRecurringId() != null || e.getDate().isAfter(today)) continue;
            if (e.getImportId() == null) {
                typed = typed == null ? e.getDate() : later(typed, e.getDate());
                continue;
            }
            Import i = imports.computeIfAbsent(e.getImportId(), k -> new Import());
            i.items.add(e);
            i.spent += Math.max(0, state.spendContribution(e));
            if (i.from == null || e.getDate().isBefore(i.from)) i.from = e.getDate();
            i.to = i.to == null ? e.getDate() : later(i.to, e.getDate());
        }
        if (imports.isEmpty()) return typed;
        if (state.getImportRegistry() != null) {
            for (ImportRegistry.StatementRecord s : state.getImportRegistry().getStatements()) {
                Import i = imports.get(s.importId);
                if (i == null) continue;
                if (s.account != null && !s.account.isBlank()) i.account = ImportRegistry.accountKey(s.bank, s.account);
                // A statement can run on for a few days after its last transaction.
                if (s.periodEnd != null && !s.periodEnd.isAfter(today)) i.to = later(i.to, s.periodEnd);
            }
        }

        LocalDate newest = imports.values().stream().map(i -> i.to).max(Comparator.naturalOrder()).orElseThrow();
        double all = 0;
        Map<LocalDate, Double> spentByEnd = new HashMap<>();
        for (List<Import> account : accounts(imports.values())) {
            LocalDate end = account.stream().map(i -> i.to).max(Comparator.naturalOrder()).orElseThrow();
            if (end.isBefore(newest.minusDays(IDLE_DAYS))) continue;
            double spent = 0;
            for (Import i : account) for (Expense e : i.items) {
                if (e.getDate().isAfter(newest.minusDays(90))) spent += Math.max(0, state.spendContribution(e));
            }
            spentByEnd.merge(end, spent, Double::sum);
            all += spent;
        }
        double enough = MIN_SHARE * all;
        return spentByEnd.entrySet().stream().filter(a -> a.getValue() > 0 && a.getValue() >= enough).map(Map.Entry::getKey)
            .min(Comparator.naturalOrder()).orElse(newest);
    }

    /** CSV files don't say which account they're of. Two for the same days are two accounts; one that carries on is the same. */
    private static Collection<List<Import>> accounts(Collection<Import> imports) {
        Map<String, List<Import>> accounts = new LinkedHashMap<>();
        for (Import i : imports) if (i.account != null) accounts.computeIfAbsent(i.account, k -> new ArrayList<>()).add(i);
        List<Import> unnamed = imports.stream().filter(i -> i.account == null)
            .sorted(Comparator.comparing((Import i) -> i.from).thenComparing(i -> i.to)).toList();
        for (Import i : unnamed) {
            // The main account doesn't carry on as a savings account with one fee.
            List<Import> same = accounts.values().stream().filter(a -> a.stream().noneMatch(i::overlaps)
                    && a.stream().mapToDouble(o -> o.spent).sum() >= MIN_SHARE * i.spent)
                .min(Comparator.comparingLong(a -> a.stream().mapToLong(i::gap).min().orElse(0))).orElse(null);
            if (same == null) accounts.put("unnamed " + accounts.size(), same = new ArrayList<>());
            same.add(i);
        }
        return accounts.values();
    }

    private static LocalDate later(LocalDate a, LocalDate b) { return a.isAfter(b) ? a : b; }

    private static double middle(List<Map<String, Double>> months, String category) {
        return median(months.stream().map(m -> m.getOrDefault(category, 0.0)).toList());
    }

    /** How much more (or, negative, less) than usual went to the category; 0 when the difference isn't worth a mention. */
    double change(String category) {
        if (moved.contains(category)) return 0;
        double was = usual.getOrDefault(category, 0.0), change = now.getOrDefault(category, 0.0) - was;
        return Math.abs(change) < MIN_CHANGE * was || Math.abs(change) < MIN_OF_TOTAL * totalUsual ? 0 : change;
    }

    /** Whether most months have nothing in this category. */
    boolean isRare(String category) { return usualWhole.getOrDefault(category, 0.0) < 0.005; }

    double totalChange() { return totalNow - totalUsual; }

    private static Map<String, Double> spend(SharedState state, List<Expense> items, int upTo) {
        return state.spendByCategory(items.stream().filter(e -> e.getDate().getDayOfMonth() <= upTo).toList());
    }

    private static double sum(Map<String, Double> spend) {
        return spend.values().stream().mapToDouble(Double::doubleValue).sum();
    }

    /** The middle month, so one holiday or car repair doesn't change what's usual. */
    private static double median(List<Double> values) {
        double[] v = values.stream().mapToDouble(Double::doubleValue).sorted().toArray();
        int mid = v.length / 2;
        return v.length % 2 == 1 ? v[mid] : (v[mid - 1] + v[mid]) / 2;
    }
}
