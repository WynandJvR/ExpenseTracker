package com.wyn.expensetracker;

import javafx.beans.property.*;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.collections.transformation.SortedList;
import javafx.stage.Stage;

import java.io.IOException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;
import java.util.stream.Collectors;

public class SharedState {

    // Core services
    private ExpenseManager manager;
    private FileStorage storage;
    private ProfileManager profileManager;
    private CategorizationRules categorizationRules;
    private ReceiptScanner receiptScanner;
    private final ProjectionEngine projectionEngine = new ProjectionEngine();
    private final CurrencyManager currencyManager = new CurrencyManager();
    private ImportRegistry importRegistry;

    // Observable collections
    private final ObservableList<String> categories;
    private final ObservableList<Expense> expenseList = FXCollections.observableArrayList();
    private final ObservableList<RecurringExpense> recurringList = FXCollections.observableArrayList();
    private final ObservableList<ImportLog> importLogs = FXCollections.observableArrayList();
    private final ObservableList<String> tags = FXCollections.observableArrayList();
    private final ObservableList<SavingsGoal> savingsGoals = FXCollections.observableArrayList();
    private final ObservableList<GoalContribution> goalContributions = FXCollections.observableArrayList();
    private final ObservableList<Debt> debts = FXCollections.observableArrayList();
    private final ObservableList<DebtPayment> debtPayments = FXCollections.observableArrayList();
    private final Set<String> dismissedAnomalyKeys = new HashSet<>();
    private final PayeeNames payeeNames = new PayeeNames();
    private final FilteredList<Expense> filteredData;

    // Settings
    private Map<YearMonth, Double> incomes;
    private Map<String, Double> budgets;
    private final StringProperty currencySymbol = new SimpleStringProperty("R");
    private final DoubleProperty recurringIncome = new SimpleDoubleProperty(0.0);

    /** The dates that Overview, Transactions and Analytics all show. */
    private final ObjectProperty<Period> period = new SimpleObjectProperty<>(Period.of(YearMonth.now()));

    // State flags
    private boolean projectionsNeedUpdate = true;
    private String currentViewName = "dashboard";

    // UI
    private Stage stage;

    // Refresh callback
    private Runnable refreshCallback;

    public SharedState(ExpenseManager manager, FileStorage storage,
                       ObservableList<String> categories, Map<YearMonth, Double> incomes,
                       Stage stage, ProfileManager profileManager) {
        this.manager = manager;
        this.storage = storage;
        this.categories = categories;
        this.incomes = incomes;
        this.stage = stage;
        this.profileManager = profileManager;
        this.filteredData = new FilteredList<>(expenseList, p -> true);
        this.budgets = new HashMap<>();
        this.categorizationRules = new CategorizationRules();
        this.receiptScanner = new ReceiptScanner();
        this.sortedCategories = categories == null ? null : new SortedList<>(categories, CATEGORY_ORDER);
    }

    /** A–Z, ignoring case: how every category dropdown and list shows them. */
    static final Comparator<String> CATEGORY_ORDER = String.CASE_INSENSITIVE_ORDER.thenComparing(Comparator.naturalOrder());
    private final SortedList<String> sortedCategories;

    /**
     * The categories A–Z, live: follows every add/rename/remove on {@link #getCategories()}.
     * Dropdowns and lists show this; code that changes categories uses getCategories().
     */
    public SortedList<String> getSortedCategories() { return sortedCategories; }

    // --- Core services ---

    public ExpenseManager getManager() { return manager; }
    public void setManager(ExpenseManager manager) { this.manager = manager; }

    public FileStorage getStorage() { return storage; }
    public void setStorage(FileStorage storage) { this.storage = storage; }

    public ProfileManager getProfileManager() { return profileManager; }

    public CategorizationRules getCategorizationRules() { return categorizationRules; }
    public void setCategorizationRules(CategorizationRules rules) { this.categorizationRules = rules; }

    public ReceiptScanner getReceiptScanner() { return receiptScanner; }

    /** Imported statements (periods, balances) for the active profile; set by the Import screen. */
    public ImportRegistry getImportRegistry() { return importRegistry; }
    public void setImportRegistry(ImportRegistry registry) { this.importRegistry = registry; }

    // --- Collections ---

    public ObservableList<String> getCategories() { return categories; }
    public ObservableList<Expense> getExpenseList() { return expenseList; }
    public ObservableList<RecurringExpense> getRecurringList() { return recurringList; }
    public ObservableList<ImportLog> getImportLogs() { return importLogs; }
    public ObservableList<String> getTags() { return tags; }
    public ObservableList<SavingsGoal> getSavingsGoals() { return savingsGoals; }
    public ObservableList<GoalContribution> getGoalContributions() { return goalContributions; }
    public ObservableList<Debt> getDebts() { return debts; }
    public ObservableList<DebtPayment> getDebtPayments() { return debtPayments; }
    public CurrencyManager getCurrencyManager() { return currencyManager; }
    public Set<String> getDismissedAnomalyKeys() { return dismissedAnomalyKeys; }
    PayeeNames getPayeeNames() { return payeeNames; }

    /** Who a transaction was with: the user's name for them, else {@link #usualName} ("" if there is none). */
    String shownName(Expense e) {
        String name = payeeNames.nameFor(e.getDescription());
        return name != null ? name : usualName(e);
    }

    /** The bank's description made readable, or just what the user typed. */
    static String usualName(Expense e) {
        String text = e.getDescription() == null ? "" : e.getDescription();
        return e.getImportId() != null || MerchantNames.isBankText(text) ? MerchantNames.withoutCapitals(MerchantNames.readable(text)) : text;
    }

    /** As {@link #shownName}, or the category when there's no description at all. */
    String title(Expense e) {
        String name = shownName(e);
        return name.isBlank() ? e.getCategory() : name;
    }

    String title(Subscription s) {
        return title(s.latest());
    }
    public FilteredList<Expense> getFilteredData() { return filteredData; }

    // --- Settings ---

    public Map<YearMonth, Double> getIncomes() { return incomes; }
    public void setIncomes(Map<YearMonth, Double> incomes) { this.incomes = incomes; }

    public Map<String, Double> getBudgets() { return budgets; }
    public void setBudgets(Map<String, Double> budgets) { this.budgets = budgets; }

    public StringProperty currencySymbolProperty() { return currencySymbol; }
    public String getCurrencySymbol() { return currencySymbol.get(); }
    public void setCurrencySymbol(String symbol) { currencySymbol.set(symbol); }

    public DoubleProperty recurringIncomeProperty() { return recurringIncome; }
    public double getRecurringIncome() { return recurringIncome.get(); }
    public void setRecurringIncome(double value) { recurringIncome.set(value); }

    // --- Period selection ---

    ObjectProperty<Period> periodProperty() { return period; }
    Period getPeriod() { return period.get(); }
    void setPeriod(Period p) { period.set(p); }

    /** The month on show, or the last one of a longer period. */
    public YearMonth getSelectedYearMonth() { return period.get().lastMonth(YearMonth.now()); }
    public void setSelectedYearMonth(YearMonth ym) { if (ym != null) period.set(Period.of(ym)); }

    /**
     * Everything in the period. A single month can be one still to come; anything longer stops at the end of
     * this month, so that a year is always the sum of its months.
     */
    List<Expense> itemsIn(Period p) {
        if (p.month() != null) return monthItemsWithProjection(p.month());
        LocalDate end = YearMonth.now().atEndOfMonth();
        return expenseList.stream().filter(e -> p.contains(e.getDate()) && !e.getDate().isAfter(end)).collect(Collectors.toList());
    }

    /** Income in the period: each whole month as that month shows it, and what came in on the other days. */
    double incomeIn(Period p) {
        if (p.month() != null) return incomeForMonth(p.month());
        double total = 0;
        for (YearMonth ym : monthsCounted()) if (p.contains(ym)) total += incomeForMonth(ym);
        LocalDate end = YearMonth.now().atEndOfMonth();
        for (Expense e : expenseList) {
            if (!isIncomeItem(e) || !p.contains(e.getDate()) || e.getDate().isAfter(end) || p.contains(YearMonth.from(e.getDate()))) continue;
            if (!isPaidByImport(e)) total += toBase(e);
        }
        return total;
    }

    /** Months up to this one that have a real transaction, not only planned ones. Oldest first. */
    SortedSet<YearMonth> monthsWithTransactions() {
        SortedSet<YearMonth> months = new TreeSet<>();
        YearMonth now = YearMonth.now();
        for (Expense e : expenseList) {
            YearMonth ym = YearMonth.from(e.getDate());
            if (e.getRecurringId() == null && !ym.isAfter(now)) months.add(ym);
        }
        return months;
    }

    /** Months up to this one with anything that is part of a total, planned payments included. Oldest first. */
    SortedSet<YearMonth> monthsCounted() {
        SortedSet<YearMonth> months = monthsWithTransactions();
        YearMonth now = YearMonth.now();
        for (Expense e : expenseList) {
            YearMonth ym = YearMonth.from(e.getDate());
            if (e.getRecurringId() != null && !ym.isAfter(now) && !e.isExcluded() && !isPaidByImport(e)) months.add(ym);
        }
        return months;
    }

    /** The months in the period to average over: those with transactions, without one that is still going on. */
    List<YearMonth> fullMonths(Period p) {
        SortedSet<YearMonth> known = monthsWithTransactions();
        if (known.isEmpty()) return List.of();
        YearMonth first = known.first();
        // The first statement seldom starts on the 1st, and part of a month would pull the average down.
        boolean whole = expenseList.stream().anyMatch(e -> e.getRecurringId() == null && Period.of(first).contains(e.getDate()) && e.getDate().getDayOfMonth() <= 3);
        LocalDate until = knownUntil();
        return known.stream().filter(m -> p.contains(m) && !m.atEndOfMonth().isAfter(until) && (whole || !m.equals(first))).toList();
    }

    /** A planned payment that the bank statement shows too: the same money, so only one of them should be listed. */
    boolean isPaidByImport(Expense e) { return shouldExcludeRecurring(e, null); }

    // --- State flags ---

    public boolean isProjectionsNeedUpdate() { return projectionsNeedUpdate; }
    public void setProjectionsNeedUpdate(boolean value) { projectionsNeedUpdate = value; }

    public String getCurrentViewName() { return currentViewName; }
    public void setCurrentViewName(String name) { currentViewName = name; }

    // --- UI ---

    public Stage getStage() { return stage; }

    // --- Refresh ---

    public void setRefreshCallback(Runnable callback) { this.refreshCallback = callback; }

    public void requestRefresh() {
        // Flags may have been toggled in place (income/refund/excluded), which the
        // list listener cannot see; recompute derived spend data on every refresh.
        invalidateSpendCache();
        if (refreshCallback != null) refreshCallback.run();
    }

    // --- Undo from a toast ---

    private Runnable undoCallback;

    public void setUndoCallback(Runnable callback) { this.undoCallback = callback; }

    /** Confirms what just happened, with an Undo button that reverses exactly that change. */
    public void confirmWithUndo(String message) {
        ExpenseManager changed = manager;
        Command command = manager.lastCommand();
        if (command == null || undoCallback == null) {
            Toast.show(message);
            return;
        }
        Toast.show(message, "Undo", () -> {
            // Only while it's still the latest change: never undo something else by surprise.
            if (manager == changed && manager.lastCommand() == command) undoCallback.run();
        });
    }

    // --- Loading a profile ---

    private interface Load { void run() throws Exception; }

    /**
     * Loads everything except the ledger from the current storage: budgets, rules, tags, goals,
     * debts and currency. Anything unreadable starts empty rather than keeping another profile's data.
     */
    public void loadProfileData() {
        budgets = new HashMap<>();
        categorizationRules = new CategorizationRules();
        importLogs.clear();
        tags.clear();
        savingsGoals.clear();
        goalContributions.clear();
        dismissedAnomalyKeys.clear();
        payeeNames.loadFrom(Map.of());
        debts.clear();
        debtPayments.clear();

        load("budgets", () -> budgets = storage.loadBudgets());
        load("categorisation rules", () -> categorizationRules.loadFrom(storage.loadCategorizationRules()));
        load("import history", () -> importLogs.setAll(storage.loadImportLogs()));
        load("tags", () -> tags.setAll(storage.loadTags()));
        load("savings goals", () -> {
            savingsGoals.setAll(storage.loadGoals());
            goalContributions.setAll(storage.loadGoalContributions());
        });
        load("shop names", () -> payeeNames.loadFrom(storage.loadPayeeNames()));
        load("dismissed notes", () -> dismissedAnomalyKeys.addAll(storage.loadDismissedAnomalies()));
        load("exchange rates", () -> {
            currencyManager.setBaseCurrency(storage.loadBaseCurrency());
            currencyManager.setExchangeRates(storage.loadExchangeRates());
        });
        setCurrencySymbol(CurrencyManager.getSymbol(currencyManager.getBaseCurrency()));
        load("debts", () -> {
            debts.setAll(storage.loadDebts());
            debtPayments.setAll(storage.loadDebtPayments());
            syncLoans();
        });
        setRecurringIncome(storage.loadRecurringIncome());
    }

    private static void load(String what, Load action) {
        try {
            action.run();
        } catch (Exception e) {
            System.err.println("Failed to load " + what + ": " + e.getMessage());
        }
    }

    // --- Convenience methods ---

    /** Why the latest ledger save failed, or null when it succeeded. */
    private String lastSaveError;

    public String getLastSaveError() { return lastSaveError; }

    /** A different profile's ledger is loaded: an earlier failure no longer applies. */
    public void clearLastSaveError() { lastSaveError = null; }

    public void saveExpenses() throws IOException {
        try {
            storage.saveExpenses(manager.getExpensesForSave());
            lastSaveError = null;
        } catch (IOException e) {
            lastSaveError = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            throw e;
        }
    }

    public void saveRecurringOverrides() throws IOException {
        try {
            storage.saveRecurringOverrides(manager.getOverrides());
        } catch (IOException e) {
            lastSaveError = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            throw e;
        }
    }

    public void syncExpenseList() {
        expenseList.setAll(manager.getExpenses());
        syncLoans();
    }

    /** Loans made from transactions follow them: more borrowed, an amount corrected, or a change undone. */
    private void syncLoans() {
        for (Debt debt : debts) {
            if (!debt.isFromTransactions()) continue;
            double borrowed = 0;
            java.time.LocalDate since = null;
            for (Expense e : expenseList) {
                if (!debt.getId().equals(e.getDebtId()) || !Loans.cameIn(e)) continue;
                borrowed += toBase(e);
                if (since == null || e.getDate().isBefore(since)) since = e.getDate();
            }
            if (since == null) continue; // its statement was removed: what was known still stands
            double rate = currencyManager.getRate(debt.getCurrency());
            debt.setPrincipal(Amounts.round2(rate > 0 ? borrowed / rate : borrowed));
            debt.setStartDate(since);
        }
    }

    public void syncRecurringList() {
        recurringList.setAll(manager.getBaseRecurringExpenses());
    }

    /**
     * Current balance of a debt: manual payments plus imported transactions matching its
     * payment keyword; with no payments at all, the scheduled (estimated) balance.
     * The balance is in the debt's own currency.
     */
    public Debt.BalanceStatus debtStatus(Debt debt) {
        return debt.resolveBalance(debtPayments, expenseList, currencyManager, java.time.LocalDate.now());
    }

    /** A debt amount (in the debt's currency) converted to the base currency. */
    public double debtToBase(Debt debt, double amount) {
        return currencyManager.toBase(amount, debt.getCurrency());
    }

    /**
     * Re-expresses every amount that is implicitly in the base currency (planned monthly
     * incomes, the recurring-income default, budgets, savings-goal targets/monthly targets
     * and goal contributions) by multiplying by {@code factor}. Used when the base currency
     * changes (factor = old-base amount -> new-base amount).
     */
    public void scaleBaseCurrencyAmounts(double factor) {
        if (incomes != null) incomes.replaceAll((k, v) -> v == null ? null : v * factor);
        setRecurringIncome(getRecurringIncome() * factor);
        if (budgets != null) budgets.replaceAll((k, v) -> v == null ? null : v * factor);
        for (SavingsGoal g : savingsGoals) {
            g.setTargetAmount(g.getTargetAmount() * factor);
            g.setMonthlyTarget(g.getMonthlyTarget() * factor);
        }
        List<GoalContribution> converted = new ArrayList<>();
        for (GoalContribution c : goalContributions) {
            converted.add(new GoalContribution(c.getGoalId(), c.getAmount() * factor, c.getDate(), c.getNote()));
        }
        goalContributions.setAll(converted);
    }

    /** Whether any base-currency-denominated setting holds a non-zero amount. */
    public boolean hasBaseCurrencyAmounts() {
        if (incomes != null && incomes.values().stream().anyMatch(v -> v != null && v != 0)) return true;
        if (getRecurringIncome() != 0) return true;
        if (budgets != null && budgets.values().stream().anyMatch(v -> v != null && v != 0)) return true;
        if (savingsGoals.stream().anyMatch(g -> g.getTargetAmount() != 0 || g.getMonthlyTarget() != 0)) return true;
        return goalContributions.stream().anyMatch(c -> c.getAmount() != 0);
    }

    public boolean monthHasImportedData(YearMonth ym) {
        return expenseList.stream()
            .anyMatch(e -> !e.isIncome() && e.getImportId() != null
                && YearMonth.from(e.getDate()).equals(ym));
    }

    // ======================== RECURRING COVERAGE (one-to-one) ========================

    /**
     * Result of matching imported transactions against generated recurring occurrences.
     * Each import covers at most one occurrence and each occurrence is covered by at most
     * one import.
     */
    public static final class RecurringCoverage {
        /** recurringIds of generated occurrences that an imported transaction already covers. */
        public final Set<String> coveredRecurringIds;
        /** Imported transactions (by identity) that were matched to a recurring occurrence. */
        public final Set<Expense> coveringImports;
        /**
         * Covering imports whose amount differs from the recurring amount by more than the usual
         * tolerance (the price changed, e.g. a subscription went from R2,000 to R4,000), mapped
         * (by identity) to the occurrence they pay.
         */
        public final Map<Expense, Expense> repricedImports;

        RecurringCoverage(Set<String> coveredRecurringIds, Set<Expense> coveringImports) {
            this(coveredRecurringIds, coveringImports, new IdentityHashMap<>());
        }

        RecurringCoverage(Set<String> coveredRecurringIds, Set<Expense> coveringImports,
                          Map<Expense, Expense> repricedImports) {
            this.coveredRecurringIds = coveredRecurringIds;
            this.coveringImports = coveringImports;
            this.repricedImports = repricedImports;
        }
    }

    private RecurringCoverage coverageCache;

    {
        // Any change to the ledger invalidates the cached coverage.
        expenseList.addListener((javafx.collections.ListChangeListener<Expense>) c -> invalidateSpendCache());
    }

    /** Drops cached spend data; call after mutating an Expense in place without touching the list. */
    public void invalidateSpendCache() {
        coverageCache = null;
        projectionCache = null;
    }

    /** Cached one-to-one coverage for the current expense list. */
    public RecurringCoverage getRecurringCoverage() {
        RecurringCoverage c = coverageCache;
        if (c == null) {
            c = computeRecurringCoverage(expenseList, currencyManager);
            coverageCache = c;
        }
        return c;
    }

    /** Maximum distance (days) between an import and the occurrence it covers. */
    public static final int COVERAGE_WINDOW_DAYS = 5;
    /** Tighter window for pairing a bill with a charge at a different price. */
    static final int REPRICE_WINDOW_DAYS = 3;

    /** Raw-amount variant (no currency conversion); kept for source compatibility. */
    public static RecurringCoverage computeRecurringCoverage(Collection<? extends Expense> expenses) {
        return computeRecurringCoverage(expenses, null);
    }

    /**
     * Pure one-to-one matching of generated recurring occurrences (spend AND income) to
     * imported transactions of the same kind. A candidate pair needs: the import is not
     * excluded/refund and has the same income flag as the occurrence; the import's
     * description names the bill ({@link Payments}); the dates are within
     * {@link #COVERAGE_WINDOW_DAYS} days (across month boundaries); and the base-currency
     * amounts are within 20%. Pairs are chosen by an optimal one-to-one matching: the
     * maximum number of pairs, and among those the smallest total date distance (then
     * amount difference), so e.g. a weekly series is not mis-paired by a greedy choice.
     * Occurrences still unpaired after that are paired with the one remaining import that
     * matches on description and date (within {@link #REPRICE_WINDOW_DAYS}) but not amount
     * (0.5x-3x) and looks like the bill's earlier payments: the bill's price changed.
     * Without this the old-price occurrence and the new-price import would both count.
     *
     * @param cm converts amounts to base currency before comparing; null compares raw amounts
     */
    public static RecurringCoverage computeRecurringCoverage(Collection<? extends Expense> expenses,
                                                             CurrencyManager cm) {
        List<Expense> imports = new ArrayList<>();
        List<Expense> occurrences = new ArrayList<>();
        for (Expense e : expenses) {
            if (e == null || e.getDate() == null) continue;
            if (e.isExcluded() || e.isRefund()) continue;
            if (e.getRecurringId() == null) {
                if (e.getImportId() != null && e.getDescription() != null) imports.add(e);
            } else {
                RecurringExpense src = e.getSourceRecurringExpense();
                if (src != null && src.getDescription() != null
                        && !src.getDescription().trim().isEmpty()) {
                    occurrences.add(e);
                }
            }
        }
        Set<String> covered = new HashSet<>();
        Set<Expense> covering = Collections.newSetFromMap(new IdentityHashMap<>());
        if (imports.isEmpty() || occurrences.isEmpty()) return new RecurringCoverage(covered, covering);

        occurrences.sort(Comparator.comparing(Expense::getDate)
            .thenComparing(Expense::getRecurringId));
        imports.sort(Comparator.comparing(Expense::getDate));
        Payments payments = new Payments(imports);
        int nOcc = occurrences.size();
        int nImp = imports.size();
        // Imports sorted by date: each occurrence only scans the imports within the window.
        long[] impDay = new long[nImp];
        double[] impAmt = new double[nImp];
        for (int i = 0; i < nImp; i++) {
            Expense imp = imports.get(i);
            impDay[i] = imp.getDate().toEpochDay();
            impAmt[i] = baseAmount(imp, cm);
        }
        // Candidate edges occurrence -> import with cost = days + small amount tie-break.
        int[][] edgeImp = new int[nOcc][];
        double[][] edgeCost = new double[nOcc][];
        int[] parent = new int[nOcc + nImp];
        for (int i = 0; i < parent.length; i++) parent[i] = i;
        for (int o = 0; o < nOcc; o++) {
            Expense occ = occurrences.get(o);
            RecurringExpense bill = occ.getSourceRecurringExpense();
            double occAmt = baseAmount(occ, cm);
            long day = occ.getDate().toEpochDay();
            int lo = lowerBound(impDay, day - COVERAGE_WINDOW_DAYS);
            int cnt = 0;
            int[] es = new int[4];
            double[] cs = new double[4];
            for (int i = lo; i < nImp && impDay[i] <= day + COVERAGE_WINDOW_DAYS; i++) {
                Expense imp = imports.get(i);
                if (imp.isIncome() != occ.isIncome()) continue;
                if (!payments.pays(imp.getDescription(), bill)) continue;
                double diff = Math.abs(impAmt[i] - occAmt);
                double tol = Math.abs(occAmt) * 0.20;
                if (diff > tol) continue;
                double rel = tol > 0 ? diff / tol : 0; // 0..1
                if (cnt == es.length) { es = Arrays.copyOf(es, cnt * 2); cs = Arrays.copyOf(cs, cnt * 2); }
                es[cnt] = i;
                cs[cnt] = Math.abs(impDay[i] - day) + rel * 1e-3;
                cnt++;
                union(parent, o, nOcc + i);
            }
            edgeImp[o] = Arrays.copyOf(es, cnt);
            edgeCost[o] = Arrays.copyOf(cs, cnt);
        }
        // Solve each connected component independently.
        Map<Integer, List<Integer>> compOcc = new LinkedHashMap<>();
        for (int o = 0; o < nOcc; o++) {
            if (edgeImp[o].length == 0) continue;
            compOcc.computeIfAbsent(find(parent, o), k -> new ArrayList<>()).add(o);
        }
        for (List<Integer> comp : compOcc.values()) {
            for (int[] pair : minCostMaxMatching(comp, edgeImp, edgeCost)) {
                covered.add(occurrences.get(pair[0]).getRecurringId());
                covering.add(imports.get(pair[1]));
            }
        }

        // Price changes: same payee, same timing, different amount. Only when it's unambiguous:
        // the one same-name charge within a few days, priced 0.5x-3x, and (when earlier months
        // were paid by imports) looking like those payments. "VODACOM AIRTIME" is not the
        // "VODACOM DEBIT ORDER" contract just because it's the same company.
        Map<RecurringExpense, List<String>> paidAs = new IdentityHashMap<>();
        for (Expense occ : occurrences) {
            if (!covered.contains(occ.getRecurringId())) continue;
            for (Expense imp : covering) {
                if (imp.getDate() != null && Math.abs(imp.getDate().toEpochDay() - occ.getDate().toEpochDay()) <= COVERAGE_WINDOW_DAYS
                        && payments.pays(imp.getDescription(), occ.getSourceRecurringExpense())) {
                    paidAs.computeIfAbsent(occ.getSourceRecurringExpense(), k -> new ArrayList<>())
                        .add(imp.getDescription());
                }
            }
        }
        Map<Expense, Expense> repriced = new IdentityHashMap<>();
        for (Expense occ : occurrences) {
            if (covered.contains(occ.getRecurringId())) continue;
            RecurringExpense bill = occ.getSourceRecurringExpense();
            double occAmt = Math.abs(baseAmount(occ, cm));
            if (occAmt <= 0) continue;
            long day = occ.getDate().toEpochDay();
            int found = -1, candidates = 0;
            for (int i = lowerBound(impDay, day - REPRICE_WINDOW_DAYS);
                 i < nImp && impDay[i] <= day + REPRICE_WINDOW_DAYS; i++) {
                Expense imp = imports.get(i);
                if (covering.contains(imp) || imp.isIncome() != occ.isIncome()) continue;
                if (!payments.pays(imp.getDescription(), bill)) continue;
                candidates++;
                double ratio = Math.abs(impAmt[i]) / occAmt;
                if (ratio >= 0.5 && ratio <= 3) found = i;
            }
            if (candidates != 1 || found < 0) continue;
            List<String> earlier = paidAs.get(occ.getSourceRecurringExpense());
            if (earlier != null) {
                String paid = imports.get(found).getDescription();
                if (earlier.stream().noneMatch(before -> MerchantNames.samePayment(before, paid))) continue;
            }
            covered.add(occ.getRecurringId());
            covering.add(imports.get(found));
            repriced.put(imports.get(found), occ);
        }
        return new RecurringCoverage(covered, covering, repriced);
    }

    /**
     * Tells which bank texts are payments of which bill. A text names the bill when it contains the
     * bill's own text. One that differs only in the reference ("RENT AB1234" one month, "RENT" the
     * next) does too, unless both were charged around the same time: then they are two payees.
     */
    private static final class Payments {
        private final Map<String, List<Long>> daysOf = new HashMap<>();
        private final Map<List<String>, Boolean> known = new HashMap<>();

        Payments(List<Expense> imports) {
            for (Expense e : imports) daysOf.computeIfAbsent(e.getDescription(), k -> new ArrayList<>()).add(e.getDate().toEpochDay());
        }

        boolean pays(String bankText, RecurringExpense bill) {
            return known.computeIfAbsent(List.of(bankText, bill.getDescription(), bill.getFrequency().name()), k -> names(bankText, bill.getDescription())
                || MerchantNames.differOnlyInReference(bankText, bill.getDescription()) && !chargedSideBySide(bankText, bill));
        }

        private static boolean names(String bankText, String bill) {
            String wanted = bill.toLowerCase().trim(), last = wanted.substring(wanted.lastIndexOf(' ') + 1);
            // Whole words, so "Rent" isn't paid by "Brent"; banks do run longer names into the next word.
            return TransactionClassifier.indexOfWord(bankText.toLowerCase(), wanted, last.length() >= 6) >= 0;
        }

        private boolean chargedSideBySide(String bankText, RecurringExpense bill) {
            long half = switch (bill.getFrequency()) { case DAILY -> 0; case WEEKLY -> 3; case BIWEEKLY -> 6; default -> 14; };
            return daysOf.entrySet().stream().filter(t -> !t.getKey().equals(bankText) && names(t.getKey(), bill.getDescription()))
                .anyMatch(t -> t.getValue().stream().anyMatch(a -> daysOf.get(bankText).stream().anyMatch(b -> Math.abs(a - b) <= half)));
        }
    }

    /** First index whose value is >= key (values sorted ascending). */
    private static int lowerBound(long[] values, long key) {
        int lo = 0, hi = values.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (values[mid] < key) lo = mid + 1; else hi = mid;
        }
        return lo;
    }

    private static int find(int[] parent, int x) {
        while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x]; }
        return x;
    }

    private static void union(int[] parent, int a, int b) {
        int ra = find(parent, a), rb = find(parent, b);
        if (ra != rb) parent[ra] = rb;
    }

    /**
     * Minimum-cost maximum bipartite matching over the given occurrences (successive
     * shortest augmenting paths, Dijkstra with Johnson potentials: each path found is the
     * globally cheapest one, so the result has the maximum number of pairs and, among
     * those, the minimum total cost). Returns {occurrenceIndex, importIndex} pairs.
     */
    private static List<int[]> minCostMaxMatching(List<Integer> occs, int[][] edgeImp, double[][] edgeCost) {
        // Node layout: 0 = source, 1..k = occurrences, then imports, last = sink.
        Map<Integer, Integer> impNode = new HashMap<>();
        List<Integer> impList = new ArrayList<>();
        int k = occs.size();
        for (int o : occs) {
            for (int i : edgeImp[o]) {
                if (!impNode.containsKey(i)) { impNode.put(i, k + 1 + impList.size()); impList.add(i); }
            }
        }
        int n = k + impList.size() + 2;
        int src = 0, sink = n - 1;
        int m = k + impList.size();
        for (int o : occs) m += edgeImp[o].length;
        FlowGraph g = new FlowGraph(n, m);
        for (int a = 0; a < k; a++) {
            int o = occs.get(a);
            g.add(src, a + 1, 0.0);
            for (int t = 0; t < edgeImp[o].length; t++) g.add(a + 1, impNode.get(edgeImp[o][t]), edgeCost[o][t]);
        }
        for (int j = 0; j < impList.size(); j++) g.add(k + 1 + j, sink, 0.0);

        double[] pot = new double[n];      // all initial costs are >= 0, so 0 is feasible
        double[] dist = new double[n];
        int[] via = new int[n];
        boolean[] done = new boolean[n];
        while (true) {
            Arrays.fill(dist, Double.POSITIVE_INFINITY);
            Arrays.fill(via, -1);
            Arrays.fill(done, false);
            dist[src] = 0;
            PriorityQueue<double[]> pq = new PriorityQueue<>((x, y) -> Double.compare(x[0], y[0]));
            pq.add(new double[] {0, src});
            while (!pq.isEmpty()) {
                double[] top = pq.poll();
                int u = (int) top[1];
                if (done[u]) continue;
                done[u] = true;
                if (u == sink) break;
                for (int e = g.head[u]; e >= 0; e = g.next[e]) {
                    if (g.cap[e] <= 0) continue;
                    int v = g.to[e];
                    if (done[v]) continue;
                    double rc = g.cost[e] + pot[u] - pot[v];
                    if (rc < 0) rc = 0; // rounding noise: reduced costs are non-negative
                    double nd = dist[u] + rc;
                    if (nd < dist[v] - 1e-12) { dist[v] = nd; via[v] = e; pq.add(new double[] {nd, v}); }
                }
            }
            if (via[sink] < 0) break;
            double dSink = dist[sink];
            // Early-stopped Dijkstra: cap unsettled distances at the sink's to keep potentials valid.
            for (int v = 0; v < n; v++) pot[v] += Math.min(dist[v], dSink);
            for (int v = sink; v != src; v = g.to[via[v] ^ 1]) {
                g.cap[via[v]] -= 1;
                g.cap[via[v] ^ 1] += 1;
            }
        }
        List<int[]> result = new ArrayList<>();
        for (int a = 0; a < k; a++) {
            for (int e = g.head[a + 1]; e >= 0; e = g.next[e]) {
                if ((e & 1) == 0 && g.to[e] != src && g.cap[e] == 0) {
                    result.add(new int[]{occs.get(a), impList.get(g.to[e] - k - 1)});
                }
            }
        }
        return result;
    }

    /** Unit-capacity residual graph in flat arrays (edge e and e^1 are a forward/back pair). */
    private static final class FlowGraph {
        final int[] head, to, cap, next;
        final double[] cost;
        int count;

        FlowGraph(int nodes, int edges) {
            head = new int[nodes];
            Arrays.fill(head, -1);
            to = new int[2 * edges]; cap = new int[2 * edges]; next = new int[2 * edges];
            cost = new double[2 * edges];
        }

        void add(int a, int b, double c) {
            int e = count;
            to[e] = b; cap[e] = 1; cost[e] = c; next[e] = head[a]; head[a] = e;
            to[e + 1] = a; cap[e + 1] = 0; cost[e + 1] = -c; next[e + 1] = head[b]; head[b] = e + 1;
            count = e + 2;
        }
    }

    private static double baseAmount(Expense e, CurrencyManager cm) {
        return cm != null ? cm.toBase(e.getAmount(), e.getCurrency()) : e.getAmount();
    }

    /**
     * Whether a generated recurring occurrence is already covered by an imported
     * transaction (one-to-one). {@code ym} is retained for source compatibility.
     */
    public boolean shouldExcludeRecurring(Expense recurring, YearMonth ym) {
        if (recurring == null || recurring.getRecurringId() == null) return false;
        return getRecurringCoverage().coveredRecurringIds.contains(recurring.getRecurringId());
    }

    /** Whether an imported transaction was matched to (covers) a recurring occurrence. */
    public boolean coversRecurring(Expense imported) {
        return imported != null && getRecurringCoverage().coveringImports.contains(imported);
    }

    /** Months that contain at least one imported (non-income) transaction. */
    public Set<YearMonth> importedMonths() {
        return expenseList.stream()
            .filter(e -> !e.isIncome() && e.getImportId() != null)
            .map(e -> YearMonth.from(e.getDate()))
            .collect(Collectors.toSet());
    }

    /**
     * Single source of truth for whether an expense counts as (gross) "spend".
     * Excludes income, refunds and excluded items, and drops a recurring occurrence
     * when an imported transaction already covers it (one-to-one). Refunds are netted
     * separately via {@link #spendContribution(Expense)} / {@link #netSpend(Collection)}.
     *
     * @param importedMonths ignored (kept for source compatibility); coverage is cached.
     */
    public boolean countsAsSpend(Expense e, Set<YearMonth> importedMonths) {
        return countsAsSpend(e);
    }

    public boolean countsAsSpend(Expense e) {
        if (e == null || e.isExcluded() || e.isIncome() || e.isRefund()) return false;
        return e.getRecurringId() == null || !shouldExcludeRecurring(e, null);
    }

    /** A refund (money back for a purchase) that reduces spend. Refund wins over income. */
    public static boolean isRefundCredit(Expense e) {
        return e.isRefund() && !e.isExcluded();
    }

    /** Income = income flag, not a refund, not excluded. */
    public static boolean isIncomeItem(Expense e) {
        return e.isIncome() && !e.isRefund() && !e.isExcluded();
    }

    /** Amount converted to the base currency. */
    public double toBase(Expense e) {
        return currencyManager.toBase(e.getAmount(), e.getCurrency());
    }

    /** Signed contribution to spend in base currency: +amount for spend, -amount for a refund, else 0. */
    public double spendContribution(Expense e) {
        if (countsAsSpend(e)) return toBase(e);
        if (isRefundCredit(e)) return -toBase(e);
        return 0;
    }

    // ---------------- Net spend (single source of truth) ----------------
    // What went out minus what came back, on the day it did. A category can go below zero, when
    // something is returned a month after it was bought: were that cut off at zero, the money
    // that came back would be missing from the totals. Every total is the sum of these cells.

    /** Net spend: month -> category -> sum of contributions. Cells that come to nothing are omitted. */
    public static Map<YearMonth, Map<String, Double>> netSpendCells(
            Collection<? extends Expense> expenses, java.util.function.ToDoubleFunction<Expense> contribution) {
        Map<YearMonth, Map<String, Double>> cells = new HashMap<>();
        for (Expense e : expenses) {
            if (e == null || e.getDate() == null) continue;
            double c = contribution.applyAsDouble(e);
            if (c == 0) continue;
            cells.computeIfAbsent(YearMonth.from(e.getDate()), k -> new HashMap<>()).merge(e.getCategory(), c, Double::sum);
        }
        cells.values().forEach(cats -> cats.values().removeIf(v -> Math.abs(v) < 1e-9));
        cells.values().removeIf(Map::isEmpty);
        return cells;
    }

    /** Net spend per category (spend minus refunds), in base currency. Below zero when more came back than went out. */
    public Map<String, Double> spendByCategory(Collection<? extends Expense> expenses) {
        Map<String, Double> result = new HashMap<>();
        for (Map<String, Double> cats : netSpendByMonthAndCategory(expenses).values()) {
            cats.forEach((cat, v) -> result.merge(cat, v, Double::sum));
        }
        result.values().removeIf(v -> Math.abs(v) < 1e-9);
        return result;
    }

    /** What went out minus what came back. */
    public double netSpend(Collection<? extends Expense> expenses) {
        return expenses.stream().mapToDouble(this::spendContribution).sum();
    }

    /** Net spend per month per category. */
    public Map<YearMonth, Map<String, Double>> netSpendByMonthAndCategory(Collection<? extends Expense> expenses) {
        return netSpendCells(expenses, this::spendContribution);
    }

    /** Net spend per month (sum of that month's categories). */
    public Map<YearMonth, Double> netSpendByMonth(Collection<? extends Expense> expenses) {
        Map<YearMonth, Double> result = new HashMap<>();
        netSpendByMonthAndCategory(expenses).forEach((ym, cats) ->
            result.put(ym, cats.values().stream().mapToDouble(Double::doubleValue).sum()));
        return result;
    }

    /** All ledger entries dated in the given month. */
    public List<Expense> expensesInMonth(YearMonth ym) {
        return expenseList.stream()
            .filter(e -> YearMonth.from(e.getDate()).equals(ym))
            .collect(Collectors.toList());
    }

    /**
     * Ledger entries for a month, plus — for months after the current one, which the
     * ledger has not generated yet — the scheduled recurring occurrences (with overrides).
     */
    public List<Expense> monthItemsWithProjection(YearMonth ym) {
        List<Expense> items = expensesInMonth(ym);
        if (ym.isAfter(YearMonth.now()) && manager != null) {
            Set<String> present = new HashSet<>();
            for (Expense e : items) if (e.getRecurringId() != null) present.add(e.getRecurringId());
            YearMonth now = YearMonth.now();
            Set<String> paid = paidEarly(expenseList, manager.getUpcomingRecurring(now.atDay(1), now.plusMonths(6).atEndOfMonth()),
                now, currencyManager).coveredRecurringIds;
            for (Expense e : manager.getUpcomingRecurring(ym.atDay(1), ym.atEndOfMonth())) {
                if (!e.isIncome() && !e.isExcluded() && !present.contains(e.getRecurringId()) && !paid.contains(e.getRecurringId())) {
                    items.add(e);
                }
            }
        }
        if (ym.isAfter(YearMonth.now())) {
            // Typical variable (non-recurring) spend from the projection engine, one
            // synthetic item per category, so the Overview matches the Projections tab.
            // Gross variable spend: this list also carries the month's recurring refund
            // occurrences, which are taken off when it is added up.
            projectedGrossVariableByCategory(ym).forEach((cat, amt) -> {
                if (amt > 1e-9) items.add(new Expense(amt, cat, ym.atDay(1), PROJECTED_VARIABLE_DESCRIPTION));
            });
        }
        return items;
    }

    private Checkup checkup;
    private int checkupKey;

    /** Repeating payments and unusual transactions, worked out again only when something they depend on changed. */
    public Checkup getCheckup() {
        int key = Objects.hash(RecurringController.ledgerSignature(expenseList), new ArrayList<>(recurringList),
            dismissedAnomalyKeys, currencyManager.getExchangeRates(), currencyManager.getBaseCurrency(), LocalDate.now());
        if (checkup == null || key != checkupKey) {
            Map<String, String> accounts = new HashMap<>();
            if (importRegistry != null) {
                for (ImportRegistry.StatementRecord r : importRegistry.getStatements()) {
                    if (r.account != null) accounts.put(r.importId, ImportRegistry.accountKey(r.bank, r.account));
                }
            }
            checkup = Checkup.of(new ArrayList<>(expenseList), recurringList, dismissedAnomalyKeys, getCurrencySymbol(),
                currencyManager, getRecurringCoverage(), LocalDate.now(), e -> accounts.get(e.getImportId()));
            checkupKey = key;
        }
        return checkup;
    }

    /** Which of the {@code coming} occurrences were paid already, and by what. */
    static RecurringCoverage paidEarly(Collection<? extends Expense> ledger, Collection<Expense> coming, YearMonth now, CurrencyManager cm) {
        LocalDate since = now.atDay(1).minusDays(COVERAGE_WINDOW_DAYS * 2L);
        List<Expense> near = new ArrayList<>();
        Set<String> present = new HashSet<>();
        for (Expense e : ledger) {
            if (e.getDate() == null || e.getDate().isBefore(since)) continue;
            near.add(e);
            if (e.getRecurringId() != null) present.add(e.getRecurringId());
        }
        for (Expense e : coming) if (!present.contains(e.getRecurringId())) near.add(e);
        return computeRecurringCoverage(near, cm);
    }

    /** Bills still to come in the window, leaving out any a statement shows were already paid early. */
    public List<Expense> upcomingBills(LocalDate from, LocalDate to) {
        List<Expense> bills = manager.getUpcomingRecurring(from, to);
        bills.removeIf(e -> e.isIncome() || e.isRefund() || e.isExcluded());
        if (!bills.isEmpty()) {
            List<Expense> all = new ArrayList<>(expenseList);
            all.addAll(bills);
            Set<String> paid = computeRecurringCoverage(all, currencyManager).coveredRecurringIds;
            bills.removeIf(e -> paid.contains(e.getRecurringId()));
        }
        bills.addAll(foundBills(from, to));
        bills.sort(Comparator.comparing(Expense::getDate));
        return bills;
    }

    /**
     * When the repeating payments found in the transactions are due again. Those on the Recurring screen are left
     * out, as their own schedule says so already, and so are any the user is cancelling or said don't repeat.
     */
    public List<Expense> foundBills(LocalDate from, LocalDate to) {
        List<Expense> due = new ArrayList<>();
        for (Checkup.Item item : getCheckup().repeating()) {
            if (item.status() != Checkup.Status.REVIEW && item.status() != Checkup.Status.STILL_CHARGING) continue;
            Subscription s = item.payment();
            // The weekly shop can come around like clockwork, but it isn't a bill.
            if (s.varies() && SubscriptionFinder.EVERYDAY.contains(s.category())) continue;
            for (int i = 1; ; i++) {
                LocalDate date = ExpenseManager.nthDate(s.frequency(), s.latest().getDate(), i);
                if (date.isAfter(to)) break;
                if (!date.isBefore(from)) due.add(new Expense(s.price(), s.category(), date, s.name()));
            }
        }
        return due;
    }

    /** Description of the synthetic items that carry projected variable spend. */
    public static final String PROJECTED_VARIABLE_DESCRIPTION = "Projected variable spending";

    private ProjectionEngine.ProjectionResult projectionCache;
    private LocalDate projectionCacheDay;

    /** Projection of the current state (cached until the ledger changes or a refresh). */
    public ProjectionEngine.ProjectionResult currentProjection() {
        YearMonth now = YearMonth.now();
        if (projectionCache == null || !LocalDate.now().equals(projectionCacheDay)) {
            List<RecurringExpense> recurring = manager != null
                ? new ArrayList<>(manager.getBaseRecurringExpenses()) : new ArrayList<>();
            ProjectionEngine.ProjectionInput input = new ProjectionEngine.ProjectionInput(
                new ArrayList<>(expenseList), recurring,
                incomes != null ? incomes : new HashMap<>(), getRecurringIncome(),
                budgets != null ? budgets : new HashMap<>(), currencyManager,
                manager != null ? manager.getOverrides() : null);
            input.knownUntil = knownUntil();
            input.scheduledCharges = scheduledCharges(recurring);
            projectionCache = projectionEngine.project(input, now, getRecurringCoverage());
            projectionCacheDay = LocalDate.now();
        }
        return projectionCache;
    }

    /**
     * What was paid for the bills on the Recurring screen before their schedule starts: the payments that would
     * have covered it, had it started earlier. A series found in the transactions helps where its dates or amounts wander.
     */
    private Set<Expense> scheduledCharges(List<RecurringExpense> schedule) {
        LocalDate oldest = expenseList.stream().map(Expense::getDate).min(Comparator.naturalOrder()).orElse(LocalDate.now());
        List<Expense> all = new ArrayList<>(expenseList);
        List<RecurringExpense> bills = schedule.stream().filter(ProjectionEngine::isRecurringSpend).toList();
        for (RecurringExpense bill : bills) {
            for (int back = 1; ; back++) {
                LocalDate date = ExpenseManager.nthDate(bill.getFrequency(), bill.getDate(), -back);
                if (date.isBefore(oldest.minusDays(COVERAGE_WINDOW_DAYS))) break;
                Expense before = new Expense(bill.getAmount(), bill.getCategory(), date, bill.getDescription(), "before|" + bill.getId() + "|" + date, bill);
                before.setCurrency(bill.getCurrency());
                all.add(before);
            }
        }
        Set<Expense> charges = Collections.newSetFromMap(new IdentityHashMap<>());
        if (bills.isEmpty()) return charges;
        charges.addAll(computeRecurringCoverage(all, currencyManager).coveringImports);
        for (Checkup.Item item : getCheckup().with(Checkup.Status.KNOWN)) {
            Subscription s = item.payment();
            // One company can send two bills, so the price has to fit as well as the name.
            if (bills.stream().anyMatch(b -> b.getFrequency() == s.frequency() && Math.abs(toBase(b) - s.price()) <= 0.2 * s.price()
                && (MerchantNames.sameMerchant(b.getDescription(), s.latest().getDescription())
                    || MerchantNames.shareWord(b.getDescription(), s.latest().getDescription())))) charges.addAll(s.charges());
        }
        return charges;
    }

    /** The last day everything is in for: with statements that's where they end, otherwise today. */
    LocalDate knownUntil() {
        LocalDate today = LocalDate.now();
        boolean imported = expenseList.stream().anyMatch(e -> e.getImportId() != null);
        LocalDate until = imported ? UsualSpend.knownUntil(this, today) : null;
        return until == null ? today : until;
    }

    /** Projected variable spend per category for a future month (empty if out of range). */
    public Map<String, Double> projectedVariableByCategory(YearMonth ym) {
        if (!ym.isAfter(YearMonth.now())) return Collections.emptyMap();
        for (ProjectionEngine.MonthProjection mp : currentProjection().monthProjections) {
            if (mp.month.equals(ym)) return mp.categoryVariable;
        }
        return Collections.emptyMap();
    }

    /** As {@link #projectedVariableByCategory} but before recurring refunds are netted in. */
    public Map<String, Double> projectedGrossVariableByCategory(YearMonth ym) {
        if (!ym.isAfter(YearMonth.now())) return Collections.emptyMap();
        for (ProjectionEngine.MonthProjection mp : currentProjection().monthProjections) {
            if (mp.month.equals(ym)) return mp.categoryVariableGross;
        }
        return Collections.emptyMap();
    }

    /** Projected variable (non-recurring) spend for a future month; 0 for past/current months. */
    public double projectedVariableSpend(YearMonth ym) {
        return projectedVariableByCategory(ym).values().stream().mapToDouble(Double::doubleValue).sum();
    }

    /** Net spend for one calendar month (future months include scheduled bills and projected variable spend). */
    public double netSpendForMonth(YearMonth ym) {
        return netSpend(monthItemsWithProjection(ym));
    }

    // ======================== INCOME ========================

    /** Planned income: explicit per-month entry, else the recurring default. */
    public double plannedIncome(YearMonth ym) {
        Double v = incomes != null ? incomes.get(ym) : null;
        return v != null ? v : getRecurringIncome();
    }

    /**
     * Actual income transactions for the month (base currency). For future months, which
     * have no generated ledger occurrences yet, scheduled recurring income is used.
     */
    public double actualIncome(YearMonth ym) {
        double total = 0;
        for (Expense e : expenseList) {
            if (!isIncomeItem(e) || !YearMonth.from(e.getDate()).equals(ym)) continue;
            // A generated income occurrence already covered by an imported credit (e.g. the
            // salary on the statement) must not be counted a second time.
            if (e.getRecurringId() != null && shouldExcludeRecurring(e, ym)) continue;
            total += toBase(e);
        }
        if (ym.isAfter(YearMonth.now()) && manager != null) {
            for (Expense e : manager.getUpcomingRecurring(ym.atDay(1), ym.atEndOfMonth())) {
                if (isIncomeItem(e)) total += toBase(e);
            }
        }
        return total;
    }

    /** The single income figure for a month, used everywhere in the app. */
    public double incomeForMonth(YearMonth ym) {
        double income = resolveMonthlyIncome(actualIncome(ym), plannedIncome(ym), ym, YearMonth.now());
        if (income > 0 || !ym.isAfter(YearMonth.now())) return income;
        // Nothing planned or scheduled: what past months suggest, as on the Projections tab.
        return currentProjection().monthProjections.stream().filter(mp -> mp.month.equals(ym))
            .mapToDouble(mp -> mp.projectedIncome).findFirst().orElse(0);
    }

    /**
     * Pure income rule: past months use actual income when there is any, else planned;
     * the current and future months use max(actual, planned) so a small early credit
     * cannot wipe out the planned salary.
     */
    public static double resolveMonthlyIncome(double actual, double planned, YearMonth ym, YearMonth now) {
        if (ym.isBefore(now)) {
            return actual > 0 ? actual : planned;
        }
        return Math.max(actual, planned);
    }
}
