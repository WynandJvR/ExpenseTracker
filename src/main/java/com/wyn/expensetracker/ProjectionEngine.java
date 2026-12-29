package com.wyn.expensetracker;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;
import java.util.stream.Collectors;

public class ProjectionEngine {

    // ======================== DATA STRUCTURES ========================

    public static class ProjectionInput {
        public final List<Expense> allExpenses;
        public final List<RecurringExpense> recurringExpenses;
        public final Map<YearMonth, Double> incomes;
        public final double recurringIncome;
        public final Map<String, Double> budgets;
        public final CurrencyManager currencyManager;
        /** Skip/edit overrides for recurring occurrences (applied to projected months). */
        public final List<OccurrenceOverride> overrides;
        /** The last day everything is in for; null when every month before the current one is complete. */
        LocalDate knownUntil;
        /** Past charges of bills on the Recurring screen: the schedule has those from now on, so they aren't forecast again. */
        Set<Expense> scheduledCharges = Set.of();

        public ProjectionInput(List<Expense> allExpenses, List<RecurringExpense> recurringExpenses,
                               Map<YearMonth, Double> incomes, double recurringIncome,
                               Map<String, Double> budgets, CurrencyManager currencyManager) {
            this(allExpenses, recurringExpenses, incomes, recurringIncome, budgets, currencyManager,
                 Collections.emptyList());
        }

        public ProjectionInput(List<Expense> allExpenses, List<RecurringExpense> recurringExpenses,
                               Map<YearMonth, Double> incomes, double recurringIncome,
                               Map<String, Double> budgets, CurrencyManager currencyManager,
                               Collection<OccurrenceOverride> overrides) {
            this.overrides = overrides != null ? new ArrayList<>(overrides) : new ArrayList<>();
            this.allExpenses = new ArrayList<>(allExpenses);
            this.recurringExpenses = new ArrayList<>(recurringExpenses);
            this.incomes = new HashMap<>(incomes);
            this.recurringIncome = recurringIncome;
            this.budgets = new HashMap<>(budgets);
            this.currencyManager = currencyManager;
        }
    }

    public static class MonthProjection {
        public final YearMonth month;
        public double projectedExpenses;
        public double projectedRecurringExpenses;
        public double projectedVariableExpenses;
        public double projectedIncome;
        public double netSavings;
        public double optimisticExpenses;
        public double pessimisticExpenses;
        public Map<String, Double> categoryBreakdown = new LinkedHashMap<>();
        public Map<String, Double> categoryRecurring = new LinkedHashMap<>();
        public Map<String, Double> categoryVariable = new LinkedHashMap<>();
        /**
         * Variable spend per category before leftover recurring refunds are netted in.
         * The Overview adds the refund occurrences itself,
         * so it must start from this gross figure to avoid subtracting the refund twice.
         */
        public Map<String, Double> categoryVariableGross = new LinkedHashMap<>();
        /** Income worked out from past months, because none is planned or scheduled. */
        boolean incomeEstimated;
        Forecaster.Range income = Forecaster.Range.NONE;
        /** Income less spending, added up from the first forecast month to this one. */
        Forecaster.Range leftOver = Forecaster.Range.NONE;

        public MonthProjection(YearMonth month) {
            this.month = month;
        }
    }

    /** Where this month ends up. {@code knownUntil} is null when nothing is known of it yet. */
    record ThisMonth(YearMonth month, LocalDate knownUntil, double spent, Forecaster.Range end) {}

    /** A past month's forecast, made from only the months before it, and what happened, without scheduled bills. */
    record PastForecast(YearMonth month, Forecaster.Range forecast, double lastMonth, double actual) {}

    /** Spending a month over the last 3 full months against the 3 before; {@code mostly} is the one payment behind it, or null. */
    record Change(String category, double before, double after, Expense mostly) {
        double difference() { return after - before; }
    }

    public static class ProjectionResult {
        public final List<MonthProjection> monthProjections;
        public final int dataMonthsAvailable;
        /** The full months the forecast is based on, oldest first, and their variable spending. */
        final List<YearMonth> months;
        final ThisMonth thisMonth;
        final List<PastForecast> past;
        final List<Change> changes;
        /** Average spending over the last 6 full months. */
        final double recentAverage;

        ProjectionResult(List<MonthProjection> monthProjections, List<YearMonth> months, ThisMonth thisMonth,
                         List<PastForecast> past, List<Change> changes, double recentAverage) {
            this.monthProjections = monthProjections;
            this.months = months;
            this.dataMonthsAvailable = months.size();
            this.thisMonth = thisMonth;
            this.past = past;
            this.changes = changes;
            this.recentAverage = recentAverage;
        }
    }

    // ======================== MAIN PROJECTION ========================

    private static double toBase(Expense e, CurrencyManager cm) {
        return cm.toBase(e.getAmount(), e.getCurrency());
    }

    public ProjectionResult project(ProjectionInput input) {
        return project(input, YearMonth.now());
    }

    /** Signed spend contribution: +amount for spend, -amount for a refund, 0 otherwise. */
    private static double signedSpend(Expense e, CurrencyManager cm) {
        if (e.isExcluded()) return 0;
        if (e.isRefund()) return -toBase(e, cm);
        if (e.isIncome()) return 0;
        return toBase(e, cm);
    }

    /**
     * Projection reusing an already-computed coverage of {@code input.allExpenses} (e.g.
     * {@link SharedState#getRecurringCoverage()}), so the matching is not redone.
     */
    public ProjectionResult project(ProjectionInput input, SharedState.RecurringCoverage coverage) {
        return project(input, YearMonth.now(), coverage);
    }

    /** Projection relative to an explicit "current month" (package-visible for tests). */
    ProjectionResult project(ProjectionInput input, YearMonth now) {
        return project(input, now, null);
    }

    /**
     * @param precomputed coverage of {@code input.allExpenses}; null computes it here
     */
    ProjectionResult project(ProjectionInput input, YearMonth now, SharedState.RecurringCoverage precomputed) {
        CurrencyManager cm = input.currencyManager;

        // One-to-one coverage of generated recurring occurrences by imported transactions.
        SharedState.RecurringCoverage coverage = precomputed != null ? precomputed
                : SharedState.computeRecurringCoverage(input.allExpenses, cm);

        // A bill due soon may have been paid a few days early: then it isn't still to come.
        Map<YearMonth, List<Expense>> occurrencesByMonth = upcomingOccurrencesByMonth(input, now);
        SharedState.RecurringCoverage early = SharedState.paidEarly(input.allExpenses,
                occurrencesByMonth.values().stream().flatMap(List::stream).toList(), now, cm);
        occurrencesByMonth.values().forEach(list -> list.removeIf(e -> !e.isIncome() && early.coveredRecurringIds.contains(e.getRecurringId())));

        // Spend-relevant items: spend (minus covered recurring occurrences) and refunds.
        List<Expense> spendItems = input.allExpenses.stream()
                .filter(e -> !e.isExcluded())
                .filter(e -> e.isRefund() || !e.isIncome())
                .filter(e -> e.getRecurringId() == null
                        || !coverage.coveredRecurringIds.contains(e.getRecurringId()))
                .collect(Collectors.toList());

        // Variable expenses = spend not generated from recurring and not an import that
        // stands in for a recurring occurrence (those are projected from their schedule).
        List<Expense> variableExpenses = spendItems.stream()
                .filter(e -> e.getRecurringId() == null)
                .filter(e -> !coverage.coveringImports.contains(e) && !early.coveringImports.contains(e))
                .filter(e -> !input.scheduledCharges.contains(e))
                .collect(Collectors.toList());

        // Variable spend net of refunds, by the app-wide rule. A month where more came back
        // than went out says nothing about the next, so for a forecast it counts as nothing.
        Map<YearMonth, Map<String, Double>> variableCells =
                SharedState.netSpendCells(variableExpenses, e -> signedSpend(e, cm));
        Map<YearMonth, Double> monthlyVariableTotals = new HashMap<>();
        Map<String, Map<YearMonth, Double>> categoryMonthlyVariable = new HashMap<>();
        variableCells.forEach((ym, cats) -> cats.forEach((cat, v) -> {
            monthlyVariableTotals.merge(ym, v, Double::sum);
            categoryMonthlyVariable.computeIfAbsent(cat, k -> new HashMap<>()).put(ym, v);
        }));

        // Only full months: part of one would drag the forecast down. A first statement seldom starts on the 1st.
        YearMonth known = input.knownUntil == null || YearMonth.from(input.knownUntil).isAfter(now) ? null : YearMonth.from(input.knownUntil);
        boolean ended = known != null && input.knownUntil.equals(known.atEndOfMonth());
        YearMonth lastFull = known == null || known.equals(now) ? now.minusMonths(1) : ended ? known : known.minusMonths(1);
        List<YearMonth> dataMonths = fullMonths(input.allExpenses, lastFull);
        double[] variable = dataMonths.stream().mapToDouble(ym -> Math.max(0, monthlyVariableTotals.getOrDefault(ym, 0.0))).toArray();
        double[] basis = variable;
        YearMonth basisEnd = dataMonths.isEmpty() ? lastFull : dataMonths.get(dataMonths.size() - 1);

        // A month that's partly in: what it has so far, plus what usually still comes.
        Forecaster.Range stillToCome = null;
        double variableSoFar = 0;
        if (known != null && !(ended && known.isBefore(now)) && !dataMonths.isEmpty()) {
            int day = input.knownUntil.getDayOfMonth();
            variableSoFar = net(variableExpenses.stream()
                    .filter(e -> YearMonth.from(e.getDate()).equals(known) && e.getDate().getDayOfMonth() <= day).toList(), cm);
            stillToCome = ended ? Forecaster.Range.NONE : usuallyAfter(day, dataMonths, variableExpenses, cm);
            // Most of a month says more about the next one than the month before it does.
            if (day >= NEARLY_FULL) {
                basis = Arrays.copyOf(variable, variable.length + 1);
                basis[variable.length] = Math.max(0, variableSoFar + stillToCome.expected());
                basisEnd = known;
            }
        }

        // Actual recurring occurrences (with skip/edit overrides) in the projected window,
        // the same source the Overview uses for future months.

        // All categories present in recurring + variable
        Set<String> allCategories = new LinkedHashSet<>();
        input.recurringExpenses.stream()
                .filter(ProjectionEngine::isRecurringSpend)
                .forEach(r -> allCategories.add(r.getCategory()));
        occurrencesByMonth.values().forEach(list -> list.stream()
                .filter(ProjectionEngine::isOccurrenceSpend)
                .forEach(e -> allCategories.add(e.getCategory())));
        categoryMonthlyVariable.keySet().forEach(allCategories::add);

        // Income from past months, for when none is planned or scheduled.
        double[] pastIncome = pastIncome(input, dataMonths, coverage, cm);

        // Build 6 month projections
        List<MonthProjection> projections = new ArrayList<>();
        for (int n = 1; n <= 6; n++) {
            YearMonth targetMonth = now.plusMonths(n);
            MonthProjection mp = new MonthProjection(targetMonth);

            // Scheduled bills per category, net of recurring refunds
            // (e.g. a monthly cashback). A negative net is taken off that category's variable
            // spend below, so a month comes to the same here as on the Overview.
            Map<String, Double> recurringNet = computeRecurringForMonth(
                    occurrencesByMonth.getOrDefault(targetMonth, Collections.emptyList()), cm);
            Map<String, Double> recurringByCategory = new LinkedHashMap<>();
            Map<String, Double> recurringCredit = new HashMap<>();
            recurringNet.forEach((cat, v) -> {
                if (v > 1e-9) recurringByCategory.put(cat, v);
                else if (v < -1e-9) recurringCredit.put(cat, -v);
            });
            double totalRecurring = recurringByCategory.values().stream().mapToDouble(Double::doubleValue).sum();

            // The total is forecast as a whole, as single categories are too uneven, and split the way
            // recent months were.
            Forecaster.Range total = Forecaster.forecast(basis, monthsBetween(basisEnd, targetMonth));
            Map<String, Double> variableByCategory = new LinkedHashMap<>();
            for (String category : allCategories) {
                Map<YearMonth, Double> monthly = categoryMonthlyVariable.getOrDefault(category, Collections.emptyMap());
                variableByCategory.put(category, Forecaster.weighted(
                        dataMonths.stream().mapToDouble(ym -> Math.max(0, monthly.getOrDefault(ym, 0.0))).toArray()));
            }
            double shares = sum(variableByCategory);
            variableByCategory.replaceAll((cat, v) -> shares <= 0 ? 0 : v / shares * total.expected());

            variableByCategory.forEach((cat, v) -> mp.categoryVariableGross.put(cat, Math.max(0, v)));

            // Recurring refunds left over after netting against recurring spend reduce the
            // category's variable spend.
            recurringCredit.forEach((cat, credit) -> variableByCategory.merge(cat, -credit, Double::sum));

            double totalVariable = sum(variableByCategory);

            mp.projectedRecurringExpenses = totalRecurring;
            mp.projectedVariableExpenses = totalVariable;
            mp.projectedExpenses = totalRecurring + mp.projectedVariableExpenses;

            double credit = total.expected() - mp.projectedVariableExpenses;
            mp.optimisticExpenses = totalRecurring + total.low() - credit;
            mp.pessimisticExpenses = totalRecurring + total.high() - credit;

            // Income
            mp.projectedIncome = SharedState.resolveMonthlyIncome(
                    computeRecurringIncomeForMonth(
                            occurrencesByMonth.getOrDefault(targetMonth, Collections.emptyList()), cm),
                    plannedIncome(input, targetMonth), targetMonth, now);
            mp.income = Forecaster.Range.exactly(mp.projectedIncome);
            if (mp.projectedIncome <= 0 && !input.incomes.containsKey(targetMonth) && !dataMonths.isEmpty()) {
                mp.income = Forecaster.forecast(pastIncome, monthsBetween(dataMonths.get(dataMonths.size() - 1), targetMonth));
                mp.projectedIncome = mp.income.expected();
                mp.incomeEstimated = mp.projectedIncome > 0;
            }

            // Net savings
            mp.netSavings = mp.projectedIncome - mp.projectedExpenses;

            // Category breakdowns
            for (String category : allCategories) {
                double catRecurring = recurringByCategory.getOrDefault(category, 0.0);
                double catVariable = variableByCategory.getOrDefault(category, 0.0);
                mp.categoryRecurring.put(category, catRecurring);
                mp.categoryVariable.put(category, Math.max(0, catVariable));
                mp.categoryBreakdown.put(category, catRecurring + Math.max(0, catVariable));
            }

            projections.add(mp);
        }

        addUp(projections);
        return new ProjectionResult(projections, dataMonths,
                thisMonth(input, now, known, spendItems, variableExpenses, dataMonths, stillToCome, basis, basisEnd, occurrencesByMonth, cm),
                past(dataMonths, variable), changes(dataMonths, spendItems, cm),
                recentAverage(dataMonths, spendItems, cm));
    }

    /** From this day on, an unfinished month is counted among the months a forecast is based on. */
    private static final int NEARLY_FULL = 20;

    private static double net(List<Expense> items, CurrencyManager cm) { return items.stream().mapToDouble(e -> signedSpend(e, cm)).sum(); }

    private static double sum(Map<String, Double> amounts) { return amounts.values().stream().mapToDouble(Double::doubleValue).sum(); }

    private static int monthsBetween(YearMonth from, YearMonth to) { return (int) from.until(to, java.time.temporal.ChronoUnit.MONTHS); }

    private static Map<YearMonth, Map<String, Double>> spend(List<Expense> items, CurrencyManager cm) {
        return SharedState.netSpendCells(items, e -> signedSpend(e, cm));
    }

    private static void addUp(List<MonthProjection> months) {
        double total = 0;
        List<Double> worse = new ArrayList<>(), better = new ArrayList<>();
        for (MonthProjection mp : months) {
            total += mp.netSavings;
            worse.add(Math.hypot(mp.pessimisticExpenses - mp.projectedExpenses, mp.income.expected() - mp.income.low()));
            better.add(Math.hypot(mp.projectedExpenses - mp.optimisticExpenses, mp.income.high() - mp.income.expected()));
            mp.leftOver = new Forecaster.Range(total - Forecaster.together(worse), total, total + Forecaster.together(better));
        }
    }

    /**
     * The months everything is in for, up to {@code lastFull}. The first statement, or the first after a gap, seldom
     * starts on the 1st, and the last before a gap can stop early. Once there are statements, a purchase or two
     * typed in don't make a month complete.
     */
    private static List<YearMonth> fullMonths(List<Expense> ledger, YearMonth lastFull) {
        Map<YearMonth, Integer> typed = new HashMap<>();
        Map<YearMonth, IntSummaryStatistics> imported = new HashMap<>(); // the days of the month
        for (Expense e : ledger) {
            if (e.getDate() == null || e.getRecurringId() != null || e instanceof RecurringExpense) continue;
            YearMonth ym = YearMonth.from(e.getDate());
            if (e.getImportId() == null) typed.merge(ym, 1, Integer::sum);
            else imported.computeIfAbsent(ym, k -> new IntSummaryStatistics()).accept(e.getDate().getDayOfMonth());
        }
        TreeSet<YearMonth> full = new TreeSet<>();
        typed.forEach((ym, count) -> { if (imported.isEmpty() || count >= 5) full.add(ym); });
        imported.forEach((ym, days) -> {
            boolean startsLate = !imported.containsKey(ym.minusMonths(1)) && days.getMin() > 3;
            boolean stopsEarly = !imported.containsKey(ym.plusMonths(1)) && ym.isBefore(lastFull) && days.getMax() < 21;
            if (!startsLate && !stopsEarly) full.add(ym);
        });
        return new ArrayList<>(full.headSet(lastFull, true));
    }

    /** What usually still comes after this day of the month. */
    private static Forecaster.Range usuallyAfter(int day, List<YearMonth> months, List<Expense> variable, CurrencyManager cm) {
        Map<YearMonth, Map<String, Double>> whole = spend(variable, cm),
                until = spend(variable.stream().filter(e -> e.getDate().getDayOfMonth() <= day).toList(), cm);
        return Forecaster.rest(months.stream()
                .mapToDouble(ym -> Math.max(0, sum(whole.getOrDefault(ym, Map.of())) - sum(until.getOrDefault(ym, Map.of())))).toArray());
    }

    private ThisMonth thisMonth(ProjectionInput input, YearMonth now, YearMonth known, List<Expense> spendItems, List<Expense> variable,
                                List<YearMonth> months, Forecaster.Range stillToCome, double[] basis, YearMonth basisEnd,
                                Map<YearMonth, List<Expense>> occurrences, CurrencyManager cm) {
        boolean started = now.equals(known);
        double bills = Math.max(0, sum(computeRecurringForMonth(occurrences.getOrDefault(now, List.of()).stream()
                .filter(e -> !started || e.getDate().isAfter(input.knownUntil)).toList(), cm)));
        // Another account, or something typed in, may already go further than the day everything is in for.
        List<Expense> soFar = spendItems.stream().filter(e -> YearMonth.from(e.getDate()).equals(now)
                && (e.getRecurringId() == null || started && !e.getDate().isAfter(input.knownUntil))).toList();
        double spent = net(soFar, cm);
        int lastDay = soFar.stream().mapToInt(e -> e.getDate().getDayOfMonth()).max().orElse(1);
        if (started) lastDay = Math.max(lastDay, input.knownUntil.getDayOfMonth());
        Forecaster.Range end = (months.isEmpty() ? Forecaster.Range.NONE : usuallyAfter(lastDay, months, variable, cm)).plus(spent + bills);
        if (!started) {
            Forecaster.Range month = basisEnd.isBefore(now) ? Forecaster.forecast(basis, monthsBetween(basisEnd, now)) : Forecaster.Range.NONE;
            return new ThisMonth(now, null, spent, soFar.isEmpty() ? month.plus(bills) : end.atLeast(month.plus(bills)));
        }
        double untilThen = net(soFar.stream().filter(e -> !e.getDate().isAfter(input.knownUntil)).toList(), cm);
        return new ThisMonth(now, input.knownUntil, spent, end.atLeast((stillToCome == null ? Forecaster.Range.NONE : stillToCome).plus(untilThen + bills)));
    }

    /** Variable spending only: what a scheduled bill came to is known now, but wasn't always then. */
    private static List<PastForecast> past(List<YearMonth> months, double[] variable) {
        return Forecaster.check(variable).stream()
                .map(c -> new PastForecast(months.get(c.month()), c.forecast(), c.lastMonth(), c.actual())).toList();
    }

    private static double recentAverage(List<YearMonth> months, List<Expense> spendItems, CurrencyManager cm) {
        Map<YearMonth, Map<String, Double>> all = spend(spendItems, cm);
        return months.stream().skip(Math.max(0, months.size() - 6)).mapToDouble(ym -> sum(all.getOrDefault(ym, Map.of()))).average().orElse(0);
    }

    /** Categories whose spending moved the most, the biggest first. */
    private static List<Change> changes(List<YearMonth> months, List<Expense> spendItems, CurrencyManager cm) {
        if (months.size() < 6) return List.of();
        List<YearMonth> after = months.subList(months.size() - 3, months.size()), before = months.subList(months.size() - 6, months.size() - 3);
        Map<YearMonth, Map<String, Double>> all = spend(spendItems, cm);
        Set<String> categories = new TreeSet<>();
        double total = 0;
        for (YearMonth ym : months.subList(months.size() - 6, months.size())) {
            categories.addAll(all.getOrDefault(ym, Map.of()).keySet());
            total += sum(all.getOrDefault(ym, Map.of())) / 6;
        }
        List<Change> changes = new ArrayList<>();
        for (String category : categories) {
            double was = Math.max(0, average(all, before, category)), is = Math.max(0, average(all, after, category)), difference = Math.abs(is - was);
            if (difference < 0.02 * total || difference < 0.15 * Math.max(was, is)) continue;
            List<YearMonth> higher = is > was ? after : before;
            Expense biggest = spendItems.stream().filter(e -> category.equals(e.getCategory()) && higher.contains(YearMonth.from(e.getDate())))
                    .max(Comparator.comparingDouble(e -> signedSpend(e, cm))).orElse(null);
            boolean mostly = biggest != null && signedSpend(biggest, cm) / 3 >= 0.6 * difference;
            changes.add(new Change(category, was, is, mostly ? biggest : null));
        }
        changes.sort(Comparator.comparingDouble((Change c) -> Math.abs(c.difference())).reversed());
        return changes;
    }

    private static double average(Map<YearMonth, Map<String, Double>> all, List<YearMonth> months, String category) {
        return months.stream().mapToDouble(ym -> all.getOrDefault(ym, Map.of()).getOrDefault(category, 0.0)).average().orElse(0);
    }

    /** Income received in each of {@code months}; one that an imported credit covers isn't counted twice. */
    private static double[] pastIncome(ProjectionInput input, List<YearMonth> months, SharedState.RecurringCoverage coverage, CurrencyManager cm) {
        Map<YearMonth, Double> received = new HashMap<>();
        for (Expense e : input.allExpenses) {
            if (e.isExcluded() || !SharedState.isIncomeItem(e) || coverage.coveredRecurringIds.contains(e.getRecurringId())) continue;
            received.merge(YearMonth.from(e.getDate()), toBase(e, cm), Double::sum);
        }
        return months.stream().mapToDouble(ym -> received.getOrDefault(ym, 0.0)).toArray();
    }

    // ======================== SCHEDULED BILLS ========================

    /**
     * Recurring occurrences (skip/edit overrides applied) in months now .. now+6, grouped
     * by month, generated by the same ExpenseManager logic the Overview uses.
     */
    static Map<YearMonth, List<Expense>> upcomingOccurrencesByMonth(ProjectionInput input, YearMonth now) {
        Map<YearMonth, List<Expense>> byMonth = new HashMap<>();
        if (input.recurringExpenses.isEmpty()) return byMonth;
        ExpenseManager scratch = new ExpenseManager();
        scratch.setOverrides(input.overrides);
        List<Expense> templates = new ArrayList<>(input.recurringExpenses);
        scratch.loadExpenses(templates);
        for (Expense e : scratch.getUpcomingRecurring(now.atDay(1), now.plusMonths(6).atEndOfMonth())) {
            byMonth.computeIfAbsent(YearMonth.from(e.getDate()), k -> new ArrayList<>()).add(e);
        }
        return byMonth;
    }

    /**
     * Signed recurring spend per category for a month: that month's spend occurrences minus
     * its refund occurrences.
     */
    private Map<String, Double> computeRecurringForMonth(List<Expense> occurrences, CurrencyManager cm) {
        Map<String, Double> result = new LinkedHashMap<>();
        for (Expense e : occurrences) {
            if (isOccurrenceSpend(e)) result.merge(e.getCategory(), toBase(e, cm), Double::sum);
            else if (SharedState.isRefundCredit(e)) result.merge(e.getCategory(), -toBase(e, cm), Double::sum);
        }
        return result;
    }

    static boolean isRecurringSpend(RecurringExpense re) {
        return !re.isIncome() && !re.isRefund() && !re.isExcluded();
    }

    private static boolean isOccurrenceSpend(Expense e) {
        return !e.isIncome() && !e.isRefund() && !e.isExcluded();
    }

    /** Scheduled recurring income (income occurrences, not refunds/excluded) for a month. */
    private double computeRecurringIncomeForMonth(List<Expense> occurrences, CurrencyManager cm) {
        double total = 0;
        for (Expense e : occurrences) {
            if (SharedState.isIncomeItem(e)) total += toBase(e, cm);
        }
        return total;
    }

    private static double plannedIncome(ProjectionInput input, YearMonth ym) {
        Double v = input.incomes.get(ym);
        return v != null ? v : input.recurringIncome;
    }
}
