package com.wyn.expensetracker;

import javafx.fxml.FXML;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.chart.BarChart;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;

import java.io.IOException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** The Overview: how the month (or any other period) is going, what needs attention, and what's coming up. */
public class DashboardController {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter SHORT_DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH);
    /** How far ahead "Coming up" looks. */
    private static final int UPCOMING_DAYS = 14;
    private static final int MAX_UPCOMING = 6;
    /** Notes shown before "Show more". */
    private static final int MAX_NOTES = 2;
    /** Shops listed before "Show all". */
    private static final int MAX_ROWS = 12;
    private static final int MAX_CHART_MONTHS = 12;
    /** A daily allowance is only honest while the transactions are this recent. */
    private static final int FRESH_DAYS = 7;

    @FXML private Label overviewSubtitle;
    @FXML private VBox welcomeBox;
    @FXML private VBox contentBox;

    @FXML private GridPane kpiGrid;
    @FXML private Label kpiInValue;
    @FXML private Label kpiInSub;
    @FXML private Label kpiOutValue;
    @FXML private Label kpiOutSub;
    @FXML private Label kpiNetValue;
    @FXML private Label kpiNetSub;
    @FXML private Label kpiBalanceValue;
    @FXML private Label kpiBalanceSub;

    @FXML private VBox attentionCard;
    @FXML private VBox attentionBox;

    @FXML private GridPane mainGrid;
    @FXML private VBox categoryBars;
    @FXML private Label categorySummaryLabel;
    @FXML private ToggleButton byCategory;
    @FXML private ToggleButton byShop;
    @FXML private Label trendTitle;
    @FXML private BarChart<String, Number> trendChart;
    @FXML private VBox upcomingCard;
    @FXML private Label upcomingSummaryLabel;
    @FXML private VBox upcomingBox;

    @FXML private GridPane extrasGrid;
    @FXML private VBox goalsProgressBox;
    @FXML private VBox debtSummaryBox;
    @FXML private VBox debtSummaryContent;
    @FXML private VBox exchangeRatesBox;
    @FXML private VBox exchangeRatesContent;

    private SharedState state;
    private Runnable onReviewUncategorized = () -> {};
    private Runnable onGoToImport = () -> {};
    private Consumer<String> onShowCategory = c -> {};
    private Consumer<TransactionType> onShowType = t -> {};
    private Runnable onOpenCheckup = () -> {};
    private Runnable onOpenDebts = () -> {};
    private Runnable onSortPayments = () -> {};
    private Consumer<YearMonth> onSelectMonth = ym -> {};
    private String summaryText = "";
    private boolean showAllNotes = false;
    private boolean showAll = false;
    private boolean initialized = false;

    public void init(SharedState state) {
        this.state = state;
        showAllNotes = false;
        if (initialized) return;
        initialized = true;

        welcomeBox.getChildren().setAll(Ui.emptyState("Welcome",
            "Import a bank statement and everything is sorted into categories for you.",
            Ui.button("Import statements", "accent-button", () -> onGoToImport.run())));
        card(kpiInValue, "Salary and other payments into your account. Refunds and transfers from your own "
            + "accounts don't count as income.\nClick to see them.", () -> onShowType.accept(TransactionType.INCOME));
        card(kpiOutValue, "What you spent, after refunds. Money moved to your own accounts or savings "
            + "pockets isn't spending, so it's left out.\nClick to see it.", () -> onShowType.accept(TransactionType.SPENDING));
        card(kpiNetValue, "Money in minus money out.\nClick to change your budgets and expected income.",
            this::handlePlan);
        card(kpiBalanceValue, "The closing balance on your most recent imported statement.\nClick to see your imports.",
            () -> onGoToImport.run());
        ToggleGroup view = new ToggleGroup();
        byCategory.setToggleGroup(view);
        byShop.setToggleGroup(view);
        view.selectedToggleProperty().addListener((obs, was, now) -> {
            if (now == null) was.setSelected(true); // one is always selected
            else if (was != null && this.state != null) updateSpending();
        });
        Ui.responsive(kpiGrid, 190, 4);
        Ui.responsive(mainGrid, 380, 2);
        Ui.responsive(extrasGrid, 300, 3);

        ChartHover.install(trendChart, this::fmt, x -> x + "  (net " + netText(x) + ")", "Click to open this month");
        ((NumberAxis) trendChart.getYAxis()).setTickLabelFormatter(new StringConverter<>() {
            @Override public String toString(Number n) { return CategoryDetailDialog.compactAmount(n.doubleValue()); }
            @Override public Number fromString(String s) { return 0; }
        });
    }

    private static void card(Label value, String explanation, Runnable open) {
        HoverTip.install(value.getParent(), explanation);
        Ui.clickable(value.getParent(), open);
    }

    // ======================== LINKS TO OTHER SCREENS ========================

    public void setNavigation(Runnable reviewUncategorized, Runnable goToImport) {
        onReviewUncategorized = reviewUncategorized;
        onGoToImport = goToImport;
    }

    /** Lets a click on a month in the trend chart switch the whole app to that month. */
    public void setOnSelectMonth(Consumer<YearMonth> select) { onSelectMonth = select; }

    /** Opens the Transactions screen filtered to one category, for the same dates. */
    public void setOnShowCategory(Consumer<String> showCategory) { onShowCategory = showCategory; }

    /** Opens every transaction that is only known as a payment, to give them categories. */
    void setOnSortPayments(Runnable sort) { onSortPayments = sort; }

    /** Opens the Check-up screen. */
    public void setOnOpenCheckup(Runnable open) { onOpenCheckup = open; }

    public void setOnOpenDebts(Runnable open) { onOpenDebts = open; }

    /** Opens the income or spending of these dates on the Transactions screen. */
    public void setOnShowType(Consumer<TransactionType> showType) { onShowType = showType; }

    /** Plain-text summary of the headline numbers, for "copy as text". */
    public String getSummaryText() { return summaryText; }

    // ======================== REFRESH ========================

    public void refresh() {
        boolean empty = state.getExpenseList().isEmpty() && state.getRecurringList().isEmpty();
        Ui.show(welcomeBox, empty);
        Ui.show(contentBox, !empty);
        if (empty) {
            overviewSubtitle.setText("");
            summaryText = "";
            return;
        }

        Period period = state.getPeriod();
        // Future months also include scheduled bills and typical spending.
        List<Expense> items = state.itemsIn(period);
        // Same source of truth as Analytics.
        Map<String, Double> byCategory = state.spendByCategory(items);
        double spent = byCategory.values().stream().mapToDouble(Double::doubleValue).sum();

        updateHeadline(period, items, spent);
        updateAttention(period, byCategory, spent);
        showAll = false;
        updateSpending();
        updateTrendChart(period);
        updateUpcoming();
        updateGoals();
        updateDebts();
        updateExchangeRates();
    }

    // ======================== HEADLINE NUMBERS ========================

    private void updateHeadline(Period period, List<Expense> items, double spent) {
        YearMonth ym = period.month();
        double income = state.incomeIn(period);
        double left = income - spent;
        boolean projected = ym != null && (ym.isAfter(YearMonth.now()) || !state.monthHasImportedData(ym) && state.actualIncome(ym) <= 0);

        kpiInValue.setText(fmt(income));
        long payments = items.stream().filter(e -> SharedState.isIncomeItem(e) && !state.isPaidByImport(e)).count();
        kpiInSub.setText(payments > 0 ? payments + " payment" + (payments == 1 ? "" : "s") + " received"
            : income > 0 ? "Expected, not on a statement yet" : "Nothing received");

        kpiOutValue.setText(signed(spent));
        kpiOutSub.setText(ym != null ? comparison(ym, items, spent, projected) : pace(period, items, spent));

        kpiNetValue.setText(signed(left));
        colour(kpiNetValue, left >= 0 ? "kpi-good" : "kpi-bad");
        kpiNetSub.setText(leftOverNote(ym, items, income, spent));

        ImportRegistry registry = state.getImportRegistry();
        ImportRegistry.StatementRecord latest = registry == null ? null : registry.latestWithBalance();
        kpiBalanceValue.setText(latest == null ? "—" : signed(latest.closingBalance));
        colour(kpiBalanceValue, latest != null && latest.closingBalance < 0 ? "kpi-bad" : null);
        kpiBalanceSub.setText(latest == null ? "Shown once you import a statement"
            : "On " + latest.coverageEnd().format(DAY) + (latest.account != null ? " · " + latest.account : ""));

        overviewSubtitle.setText(subtitle(period, items, spent, projected, registry == null ? 0 : registry.getStatements().size()));
        summaryText = period + "\nMoney in: " + fmt(income) + "\nMoney out: " + signed(spent)
            + "\nLeft over: " + signed(left) + (latest == null ? "" : "\nBalance: " + signed(latest.closingBalance)) + "\n";
    }

    private String subtitle(Period period, List<Expense> items, double spent, boolean projected, int statements) {
        if (period.month() == null) {
            LocalDate today = LocalDate.now();
            List<LocalDate> days = items.stream().filter(e -> e.getRecurringId() == null && !e.getDate().isAfter(today)).map(Expense::getDate).sorted().toList();
            LocalDate known = state.knownUntil();
            long planned = items.stream().filter(e -> e.getRecurringId() != null && e.getDate().isAfter(known) && state.countsAsSpend(e)).count();
            return days.isEmpty() ? "Nothing on these dates." : days.size() + " transaction" + (days.size() == 1 ? "" : "s")
                + " from " + days.get(0).format(DAY) + " to " + days.get(days.size() - 1).format(DAY)
                + (planned == 0 ? "." : ", and " + planned + " planned payment" + (planned == 1 ? "" : "s") + " since then.");
        }
        String expected = "";
        if (period.month().equals(YearMonth.now()) && state.currentProjection().dataMonthsAvailable >= 3) {
            ProjectionEngine.ThisMonth end = state.currentProjection().thisMonth;
            if (end != null && end.knownUntil() != null && end.end().expected() > spent) {
                expected = "On course to spend about " + fmt(Math.rint(end.end().expected())).replaceFirst("[.,]00$", "") + " this month. ";
            }
        }
        if (expected.isEmpty() && projected) expected = "Projected from expected income, scheduled bills and typical spending. ";
        return expected + (statements == 0 ? "Import a bank statement to see where your money goes."
            : "Based on " + statements + " imported statement" + (statements == 1 ? "" : "s") + ".");
    }

    /** What a longer period comes to in a month, or a shorter one in a day. */
    private String pace(Period period, List<Expense> items, double spent) {
        if (spent <= 0) return "After refunds";
        List<YearMonth> months = state.fullMonths(period);
        if (months.size() >= 2) {
            Map<YearMonth, Double> byMonth = state.netSpendByMonth(items);
            return "About " + fmt(months.stream().mapToDouble(m -> byMonth.getOrDefault(m, 0.0)).average().orElse(0)) + " a month";
        }
        if (!period.canStep()) return "After refunds";
        LocalDate today = LocalDate.now(), end = period.to().isAfter(today) ? today : period.to();
        long days = ChronoUnit.DAYS.between(period.from(), end) + 1;
        return days < 2 ? "After refunds" : "About " + fmt(spent / days) + " a day over " + days + " days";
    }

    /** Against last month: the same days of it when this month isn't over. */
    private String comparison(YearMonth ym, List<Expense> items, double spent, boolean projected) {
        YearMonth before = ym.minusMonths(1);
        boolean partial = ym.equals(YearMonth.now());
        double now = spent, then = state.netSpendForMonth(before);
        if (partial) {
            int today = LocalDate.now().getDayOfMonth();
            now = state.netSpend(upToDay(items, today));
            then = state.netSpend(upToDay(state.expensesInMonth(before), today));
        }
        if (then <= 0) return projected ? "Scheduled bills and typical spending" : "After refunds";
        double change = (now - then) / then * 100;
        return String.format("%s %.0f%% vs %s%s", change >= 0 ? "▲" : "▼", Math.abs(change),
            before.getMonth().getDisplayName(TextStyle.SHORT, Locale.ENGLISH), partial ? " (same days)" : "");
    }

    private static List<Expense> upToDay(List<Expense> items, int day) {
        return items.stream().filter(e -> e.getDate().getDayOfMonth() <= day).collect(Collectors.toList());
    }

    private String leftOverNote(YearMonth ym, List<Expense> items, double income, double spent) {
        if (income <= 0) return spent > 0 ? "No money came in" : "";
        LocalDate today = LocalDate.now();
        boolean fresh = items.stream().anyMatch(e -> e.getRecurringId() == null
            && !e.getDate().isAfter(today) && e.getDate().isAfter(today.minusDays(FRESH_DAYS)));
        if (YearMonth.now().equals(ym) && fresh) {
            double bills = state.upcomingBills(today.plusDays(1), ym.atEndOfMonth()).stream().mapToDouble(state::toBase).sum();
            double perDay = safePerDay(income, spent, bills, ym.lengthOfMonth() - today.getDayOfMonth() + 1);
            if (perDay > 0) return fmt(perDay) + " a day until month end" + (bills > 0 ? ", after bills" : "");
            if (income >= spent) return "Already spoken for by " + fmt(bills) + " in bills";
        }
        return income >= spent ? String.format("You kept %.0f%% of what came in", Math.min(1, (income - spent) / income) * 100)
            : "You spent more than came in";
    }

    /** What can be spent each remaining day (today included) with the bills still to come set aside. */
    static double safePerDay(double income, double spent, double billsToCome, int daysLeft) {
        return daysLeft <= 0 ? 0 : Math.max(0, (income - spent - billsToCome) / daysLeft);
    }

    private static void colour(Label value, String styleClass) {
        value.getStyleClass().removeAll("kpi-good", "kpi-bad");
        if (styleClass != null) value.getStyleClass().add(styleClass);
    }

    // ======================== NEEDS ATTENTION ========================

    /** One list of everything worth acting on, the most useful first. The card is hidden when there's nothing. */
    private void updateAttention(Period period, Map<String, Double> byCategory, double spent) {
        List<Node> notes = new ArrayList<>();
        if (period.month() != null) addOverBudget(notes, byCategory); // budgets are for a month
        addCheckup(notes);
        addLoans(notes);
        addUncategorized(notes);
        addStatementProblems(notes);
        double payments = byCategory.getOrDefault(TransactionClassifier.PAYMENTS, 0.0);
        if (spent > 0 && payments / spent > 0.2) {
            notes.add(Ui.notice("info", String.format("%.0f%% of this spending is just “Payments”", payments / spent * 100),
                "Give the regular ones a category (rent, internet…) and the rest follow automatically.",
                Ui.button("Review", "secondary-button", () -> onSortPayments.run())));
        }
        for (Anomaly a : period.month() == null ? List.<Anomaly>of() : anomaliesToShow(state, period.month())) {
            notes.add(Ui.notice(a.getSeverity() > 0.6 ? "warn" : "info", a.getMessage(), null,
                Ui.button("Dismiss", "ghost-button", () -> dismiss(a))));
        }

        Ui.show(attentionCard, !notes.isEmpty());
        int shown = showAllNotes || notes.size() <= MAX_NOTES + 1 ? notes.size() : MAX_NOTES;
        attentionBox.getChildren().setAll(notes.subList(0, shown));
        if (shown < notes.size()) {
            attentionBox.getChildren().add(Ui.button("Show " + (notes.size() - shown) + " more", "ghost-button", () -> {
                showAllNotes = true;
                refresh();
            }));
        }
    }

    private void addOverBudget(List<Node> notes, Map<String, Double> byCategory) {
        List<String> over = state.getBudgets().entrySet().stream()
            .filter(b -> b.getValue() != null && b.getValue() > 0 && byCategory.getOrDefault(b.getKey(), 0.0) > b.getValue())
            .sorted(Comparator.comparingDouble(b -> b.getValue() - byCategory.get(b.getKey())))
            .map(b -> b.getKey() + " by " + fmt(byCategory.get(b.getKey()) - b.getValue()))
            .toList();
        if (over.isEmpty()) return;
        notes.add(Ui.notice("warn", over.size() == 1 ? "One category is over budget" : over.size() + " categories are over budget",
            String.join(" · ", over), Ui.button("Budgets", "secondary-button", this::handlePlan)));
    }

    private void addCheckup(List<Node> notes) {
        Checkup checkup = state.getCheckup();
        if (checkup.waiting() == 0) return;
        List<Checkup.Item> stillCharging = checkup.with(Checkup.Status.STILL_CHARGING), review = checkup.with(Checkup.Status.REVIEW);
        List<String> parts = new ArrayList<>();
        if (!stillCharging.isEmpty()) parts.add(state.title(stillCharging.get(0).payment()) + " is still charging you");
        if (!review.isEmpty()) {
            parts.add(review.size() + " repeating payment" + (review.size() == 1 ? "" : "s") + " costing "
                + fmt(review.stream().mapToDouble(i -> i.payment().perYear()).sum()) + " a year");
        }
        int odd = checkup.unusual().size();
        if (odd > 0) parts.add(odd + " unusual transaction" + (odd == 1 ? "" : "s"));
        notes.add(Ui.notice(stillCharging.isEmpty() ? "info" : "warn",
            checkup.waiting() == 1 ? "One thing to check" : checkup.waiting() + " things to check", String.join(" · ", parts),
            Ui.button("Check-up", "secondary-button", () -> onOpenCheckup.run())));
    }

    private void addLoans(List<Node> notes) {
        List<Loans.Suggestion> found = Loans.suggestions(state);
        if (found.isEmpty()) return;
        boolean borrowed = found.stream().anyMatch(Loans.Suggestion::borrowed);
        notes.add(Ui.notice("info", found.size() == 1 ? "One transaction looks like a loan" : found.size() + " transactions look like loans",
            borrowed ? "Borrowed money isn't income. Say yes or no, and the totals follow." : "Say yes, and they come off what you owe.",
            Ui.button("Check", "secondary-button", () -> onOpenDebts.run())));
    }

    private void addUncategorized(List<Node> notes) {
        long n = state.getManager().getExpenses().stream()
            .filter(e -> e.getRecurringId() == null && !e.isExcluded())
            .filter(e -> TransactionClassifier.UNCATEGORIZED.equals(e.getCategory()))
            .count();
        if (n == 0) return;
        notes.add(Ui.notice("info", n + " transaction" + (n == 1 ? " needs" : "s need") + " a category",
            "Choose one once and similar transactions follow from then on.",
            Ui.button("Sort them", "secondary-button", () -> onReviewUncategorized.run())));
    }

    private void addStatementProblems(List<Node> notes) {
        ImportRegistry registry = state.getImportRegistry();
        if (registry == null) return;
        long unbalanced = registry.getStatements().stream().filter(s -> s.openingBalance != null && !s.reconciled).count();
        if (unbalanced > 0) {
            notes.add(Ui.notice("warn", unbalanced + " statement" + (unbalanced == 1 ? " doesn't" : "s don't") + " add up",
                "Some lines may not have been read correctly, so totals could be off.",
                Ui.button("See imports", "secondary-button", () -> onGoToImport.run())));
        }
        registry.getStatements().stream().max(Comparator.comparing(ImportRegistry.StatementRecord::coverageEnd))
            .filter(latest -> latest.periodEnd != null && latest.periodEnd.isBefore(LocalDate.now().minusDays(35)))
            .ifPresent(latest -> notes.add(Ui.notice("info", "Your latest statement ends " + latest.periodEnd.format(DAY),
                "Import a newer one to bring this up to date.",
                Ui.button("Import", "secondary-button", () -> onGoToImport.run()))));
    }

    private void dismiss(Anomaly a) {
        TransactionActions.Result r = new TransactionActions(state).decide(List.of(), a.getDismissKey());
        if (r.ok()) state.confirmWithUndo("Note hidden"); else Toast.show(r.error());
    }

    /** Notes about the month as a whole (not yet dismissed). Single transactions are on the Check-up screen. */
    static List<Anomaly> anomaliesToShow(SharedState state, YearMonth ym) {
        // The full ledger: the detector needs the recurring occurrences to recognise the
        // imports that pay them (and not flag rent day as a spike every month).
        List<Anomaly> anomalies = AnomalyDetector.detect(new ArrayList<>(state.getExpenseList()), ym,
            state.getCurrencySymbol(), state.getCurrencyManager(), state.getRecurringCoverage());
        anomalies.removeIf(a -> a.getExpense() != null || state.getDismissedAnomalyKeys().contains(a.getDismissKey())
            // A new category is something the user just did, not news.
            || a.getType() == Anomaly.AnomalyType.NEW_CATEGORY
            || a.getType() == Anomaly.AnomalyType.SPENDING_SPIKE && isBillDay(state, a.getDate()));
        return anomalies;
    }

    /** Whether most of that day's spending was payments that come back regularly, like rent on the 1st. */
    private static boolean isBillDay(SharedState state, LocalDate day) {
        Set<Expense> repeating = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Checkup.Item item : state.getCheckup().repeating()) repeating.addAll(item.payment().charges());
        double all = 0, bills = 0;
        for (Expense e : state.getExpenseList()) {
            if (!e.getDate().equals(day) || !state.countsAsSpend(e)) continue;
            all += state.toBase(e);
            if (repeating.contains(e)) bills += state.toBase(e);
        }
        return bills > all / 2;
    }

    // ======================== CATEGORIES ========================

    private void updateSpending() {
        Period period = state.getPeriod();
        List<Expense> items = state.itemsIn(period);
        categoryBars.getChildren().clear();
        if (byShop.isSelected()) updateShops(period, items); else updateCategories(period, items);
        if (categoryBars.getChildren().isEmpty()) {
            categoryBars.getChildren().add(Ui.label("No spending on these dates.", "empty-state-hint"));
        }
    }

    /** Horizontal bars, largest first, each with its share and, for one month, its budget. */
    private void updateCategories(Period period, List<Expense> items) {
        Map<String, Double> byCategory = state.spendByCategory(items);
        double total = byCategory.values().stream().mapToDouble(v -> Math.max(0, v)).sum();
        YearMonth ym = period.month();
        Map<String, Double> budgets = ym == null ? Map.of() : state.getBudgets();
        double budgeted = 0, budgetedSpend = 0;
        for (Map.Entry<String, Double> b : budgets.entrySet()) {
            if (b.getValue() == null) continue;
            budgeted += b.getValue();
            budgetedSpend += Math.max(0, byCategory.getOrDefault(b.getKey(), 0.0));
        }
        double left = budgeted - budgetedSpend;
        UsualSpend usual = ym == null ? null : UsualSpend.of(state, ym, LocalDate.now());
        setCategorySummary(budgeted <= 0 ? againstUsual(usual)
            : left >= 0 ? fmt(left) + " of " + fmt(budgeted) + " budget left"
            : fmt(-left) + " over your " + fmt(budgeted) + " budget");

        List<Map.Entry<String, Double>> largestFirst = byCategory.entrySet().stream()
            .filter(e -> Math.abs(e.getValue()) > 0.005) // below zero when more came back than went out
            .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
            .toList();
        if (largestFirst.isEmpty()) return;
        List<YearMonth> months = ym == null ? state.fullMonths(period) : List.of();
        Map<YearMonth, Map<String, Double>> byMonth = months.size() < 2 ? Map.of() : state.netSpendByMonthAndCategory(items);
        double max = largestFirst.get(0).getValue();
        for (Map.Entry<String, Double> e : showAll ? largestFirst : largestFirst.subList(0, Math.min(MAX_ROWS, largestFirst.size()))) {
            VBox row = categoryRow(period, e.getKey(), e.getValue(), total, max,
                Objects.requireNonNullElse(budgets.get(e.getKey()), 0.0), usual);
            if (months.size() >= 2) {
                double average = months.stream().mapToDouble(m -> byMonth.getOrDefault(m, Map.of()).getOrDefault(e.getKey(), 0.0)).average().orElse(0);
                if (average >= 0.5) row.getChildren().add(Ui.label("About " + fmt(average) + " a month", "bar-note"));
            }
            categoryBars.getChildren().add(row);
        }
        if (!showAll && largestFirst.size() > MAX_ROWS) categoryBars.getChildren().add(showAllButton(largestFirst.size()));
    }

    private void setCategorySummary(String text) {
        categorySummaryLabel.setText(text);
        Ui.show(categorySummaryLabel, !text.isEmpty());
    }

    /** The same spending by who it went to: "how much rent did I pay this year" even when rent has no category of its own. */
    private void updateShops(Period period, List<Expense> items) {
        setCategorySummary("");
        record Row(Shop shop, double total) {}
        List<Row> rows = Shop.group(items.stream().filter(e -> state.countsAsSpend(e) || SharedState.isRefundCredit(e)).toList()).stream()
            .map(shop -> new Row(shop, shop.rows().stream().mapToDouble(state::spendContribution).sum()))
            .filter(r -> Math.abs(r.total()) > 0.005).sorted(Comparator.comparingDouble(Row::total).reversed()).toList();
        if (rows.isEmpty()) return;
        double total = rows.stream().mapToDouble(r -> Math.max(0, r.total())).sum(), max = rows.get(0).total();
        for (Row r : showAll ? rows : rows.subList(0, Math.min(MAX_ROWS, rows.size()))) {
            int times = r.shop().rows().size();
            String name = state.title(r.shop().latest()), category = r.shop().category();
            VBox row = Ui.barRow(name, signed(r.total()), share(r.total(), total), r.total() / max, null);
            row.getChildren().add(Ui.label(r.total() < 0 ? MORE_CAME_BACK : (times == 1 ? "Once, on " + r.shop().latest().getDate().format(DAY) : times + " payments, "
                + fmt(r.total() / times) + " on average") + (category == null || category.equals(name) ? "" : " · " + category), "bar-note"));
            Ui.clickable(row, () -> DrillDownDialog.show(state, name, r.shop().rows()));
            HoverTip.install(row, "Click to see them");
            categoryBars.getChildren().add(row);
        }
        if (!showAll && rows.size() > MAX_ROWS) {
            categoryBars.getChildren().add(showAllButton(rows.size()));
        }
    }

    private javafx.scene.control.Button showAllButton(int count) {
        return Ui.button("Show all " + count, "ghost-button", () -> {
            showAll = true;
            updateSpending();
        });
    }

    private String againstUsual(UsualSpend usual) {
        if (usual == null || usual.totalUsual() <= 0) return "";
        double change = usual.totalChange();
        return Math.abs(change) < 0.05 * usual.totalUsual() ? "About what you usually spend"
            : fmt(Math.abs(change)) + (change > 0 ? " more" : " less") + " than usual";
    }

    private static final String MORE_CAME_BACK = "More came back than you spent: a refund for something bought earlier";

    /** Its part of everything spent; a refund isn't a part of that. */
    private static String share(double amount, double total) { return amount <= 0 ? "" : String.format("%.0f%%", amount / total * 100); }

    private VBox categoryRow(Period period, String category, double spent, double total, double max, double budget,
                             UsualSpend usual) {
        // Relative to the budget when there is one, otherwise to the largest category.
        double used = budget > 0 ? spent / budget : 0;
        String fill = budget <= 0 ? null : used > 1 ? "bar-fill-over" : used >= 0.8 ? "bar-fill-near" : "bar-fill-ok";
        VBox row = Ui.barRow(category, signed(spent), share(spent, total), budget > 0 ? used : spent / max, fill);
        if (spent < 0) {
            row.getChildren().add(Ui.label(MORE_CAME_BACK, "bar-note"));
        } else if (budget > 0) {
            row.getChildren().add(Ui.label(used <= 1 ? fmt(budget - spent) + " left of " + fmt(budget)
                : fmt(spent - budget) + " over the " + fmt(budget) + " budget", "bar-note", used <= 1 ? "bar-note-ok" : "bar-note-over"));
        } else if (usual != null && usual.change(category) != 0) {
            double change = usual.change(category);
            row.getChildren().add(Ui.label(usual.isRare(category) ? "Not something you spend on most months"
                : fmt(Math.abs(change)) + (change > 0 ? " more" : " less") + " than usual", "bar-note"));
        }
        Ui.clickable(row, () -> CategoryDetailDialog.show(state, category, period, () -> onShowCategory.accept(category)));
        MenuItem setBudget = new MenuItem(budget > 0 ? "Change budget…" : "Set a budget…");
        setBudget.setOnAction(e -> BudgetDialog.open(state, category));
        ContextMenu menu = new ContextMenu(setBudget);
        row.setOnContextMenuRequested(e -> menu.show(row, e.getScreenX(), e.getScreenY()));
        HoverTip.install(row, "Click for the trend and where it goes");
        return row;
    }

    @FXML
    private void handlePlan() { BudgetDialog.open(state, null); }

    // ======================== TREND ========================

    /** "R1,234.56 saved" / "R99.00 short" for the trend read-out heading. */
    private String netText(String monthLabel) {
        double in = 0, out = 0;
        for (XYChart.Series<String, Number> s : trendChart.getData()) {
            for (XYChart.Data<String, Number> d : s.getData()) {
                if (!d.getXValue().equals(monthLabel)) continue;
                if ("Money in".equals(s.getName())) in = d.getYValue().doubleValue(); else out = d.getYValue().doubleValue();
            }
        }
        double net = in - out;
        return fmt(Math.abs(net)) + (net >= 0 ? " kept" : " overspent");
    }

    /** Money in vs money out for each month of the period; for a single month, the six up to it. */
    private void updateTrendChart(Period period) {
        XYChart.Series<String, Number> in = new XYChart.Series<>();
        in.setName("Money in");
        XYChart.Series<String, Number> out = new XYChart.Series<>();
        out.setName("Money out");
        DateTimeFormatter label = DateTimeFormatter.ofPattern("MMM yy", Locale.ENGLISH);
        // Future months and months with no transactions would show misleading zeros.
        List<YearMonth> months = state.monthsCounted().stream().filter(period::overlaps).toList();
        boolean few = months.size() < 2;
        if (few) {
            YearMonth end = state.getSelectedYearMonth();
            months = state.monthsCounted().stream().filter(m -> !m.isAfter(end) && m.isAfter(end.minusMonths(6))).toList();
        }
        int all = months.size();
        months = months.subList(Math.max(0, all - MAX_CHART_MONTHS), all);
        trendTitle.setText(few ? "Last 6 months" : all > MAX_CHART_MONTHS ? "Last " + MAX_CHART_MONTHS + " months of these" : "Month by month");
        for (YearMonth ym : months) {
            String key = ym.format(label);
            in.getData().add(new XYChart.Data<>(key, state.actualIncome(ym)));
            out.getData().add(new XYChart.Data<>(key, state.netSpendForMonth(ym)));
        }
        trendChart.getData().setAll(List.of(in, out));
        for (XYChart.Series<String, Number> s : trendChart.getData()) {
            for (XYChart.Data<String, Number> d : s.getData()) {
                if (d.getNode() == null) continue;
                YearMonth ym = YearMonth.parse(d.getXValue(), label);
                d.getNode().setOnMouseClicked(ev -> onSelectMonth.accept(ym));
                d.getNode().getStyleClass().add("clickable");
            }
        }
    }

    // ======================== COMING UP ========================

    private void updateUpcoming() {
        LocalDate today = LocalDate.now();
        List<Expense> bills = state.upcomingBills(today.plusDays(1), today.plusDays(UPCOMING_DAYS));
        Ui.show(upcomingCard, !bills.isEmpty());
        upcomingSummaryLabel.setText(bills.size() + " bill" + (bills.size() == 1 ? "" : "s") + " · "
            + fmt(bills.stream().mapToDouble(state::toBase).sum()));
        upcomingBox.getChildren().clear();
        for (Expense bill : bills.subList(0, Math.min(MAX_UPCOMING, bills.size()))) {
            long days = ChronoUnit.DAYS.between(today, bill.getDate());
            VBox text = new VBox(1, Ui.label(state.title(bill), "list-row-text"),
                Ui.label(days == 1 ? "tomorrow" : "in " + days + " days", "faint-text"));
            HBox.setHgrow(text, Priority.ALWAYS);
            Label amount = Ui.label(CurrencyManager.fmt(bill.getAmount(),
                state.getCurrencyManager().resolveExpenseCurrency(bill)), "list-row-amount");
            amount.setMinWidth(Region.USE_PREF_SIZE);
            HBox row = new HBox(12, Ui.label(bill.getDate().format(SHORT_DAY), "list-row-date"), text, amount);
            row.setAlignment(Pos.CENTER_LEFT);
            row.getStyleClass().add("list-row");
            upcomingBox.getChildren().add(row);
        }
        if (bills.size() > MAX_UPCOMING) {
            upcomingBox.getChildren().add(Ui.label("and " + (bills.size() - MAX_UPCOMING) + " more", "faint-text"));
        }
    }

    // ======================== GOALS, DEBTS, EXCHANGE RATES ========================

    private void updateGoals() {
        goalsProgressBox.getChildren().clear();
        if (state.getSavingsGoals().isEmpty()) {
            goalsProgressBox.getChildren().add(Ui.wrapped("Saving for something? Add a goal and track it here.", "empty-state-hint"));
        }
        for (SavingsGoal goal : state.getSavingsGoals()) {
            double saved = state.getGoalContributions().stream()
                .filter(c -> c.getGoalId().equals(goal.getId())).mapToDouble(GoalContribution::getAmount).sum();
            double ratio = goal.getTargetAmount() > 0 ? saved / goal.getTargetAmount() : 0;
            VBox row = Ui.barRow(goal.getName(), fmt(saved), String.format("%.0f%%", ratio * 100), ratio,
                ratio >= 1 ? "bar-fill-ok" : null);
            row.getChildren().add(goalNote(goal, saved));
            Ui.clickable(row, () -> GoalDialog.open(state, goal));
            HoverTip.install(row, "Click to add money or change it");
            goalsProgressBox.getChildren().add(row);
        }
    }

    /** What's left, and what that takes each month when there's a deadline. */
    private Label goalNote(SavingsGoal goal, double saved) {
        double toGo = goal.getTargetAmount() - saved;
        if (toGo <= 0) return Ui.wrapped("Reached", "bar-note", "bar-note-ok");
        if (goal.getDeadline() == null) return Ui.wrapped(fmt(toGo) + " to go", "bar-note");
        LocalDate today = LocalDate.now();
        if (goal.getDeadline().isBefore(today)) {
            return Ui.wrapped(fmt(toGo) + " short; was due " + goal.getDeadline().format(DAY), "bar-note", "bar-note-over");
        }
        long months = Math.max(1, Math.round(ChronoUnit.DAYS.between(today, goal.getDeadline()) / 30.44));
        return Ui.wrapped(fmt(toGo) + " to go by " + goal.getDeadline().format(DAY) + " · "
            + fmt(toGo / months) + " a month", "bar-note");
    }

    @FXML
    private void handleAddGoal() { GoalDialog.open(state, null); }

    private void updateDebts() {
        Ui.show(debtSummaryBox, !state.getDebts().isEmpty());
        debtSummaryContent.getChildren().clear();
        double owed = 0, monthly = 0;
        for (Debt debt : state.getDebts()) {
            // Manual payments plus imported ones matching the debt's keyword; with none, the
            // scheduled balance (estimated). Amounts are in the debt's own currency.
            Debt.BalanceStatus status = state.debtStatus(debt);
            double payment = debt.getMonthlyPayment() > 0 ? debt.getMonthlyPayment() : debt.calculateMonthlyPayment();
            boolean paidOff = status.balance <= 0.01;
            double progress = debt.getPrincipal() > 0 ? (debt.getPrincipal() - status.balance) / debt.getPrincipal() : paidOff ? 1 : 0;
            owed += state.debtToBase(debt, status.balance);
            if (!paidOff) monthly += state.debtToBase(debt, payment);

            String currency = CurrencyManager.CURRENCIES.containsKey(debt.getCurrency()) ? debt.getCurrency()
                : state.getCurrencyManager().getBaseCurrency();
            VBox row = Ui.barRow(debt.getName(), CurrencyManager.fmt(status.balance, currency), null, progress,
                paidOff ? "bar-fill-ok" : null);
            row.getChildren().add(Ui.label(paidOff ? "Paid off" : String.format("%.0f%% paid off%s",
                Math.max(0, progress) * 100, status.estimated ? ", estimated" : ""), "bar-note"));
            debtSummaryContent.getChildren().add(row);
        }
        debtSummaryContent.getChildren().add(Ui.wrapped(
            fmt(owed) + " owed" + (monthly > 0 ? " · " + fmt(monthly) + " a month in repayments" : ""), "card-footer"));
    }

    private void updateExchangeRates() {
        CurrencyManager cm = state.getCurrencyManager();
        Set<String> missing = new TreeSet<>();
        for (Expense e : state.getExpenseList()) {
            if (e.getCurrency() != null && !e.getCurrency().equals(cm.getBaseCurrency()) && !cm.hasRate(e.getCurrency())) {
                missing.add(e.getCurrency());
            }
        }
        Ui.show(exchangeRatesBox, !cm.getExchangeRates().isEmpty() || !missing.isEmpty());
        exchangeRatesContent.getChildren().clear();
        cm.getExchangeRates().forEach((code, rate) -> exchangeRatesContent.getChildren().add(
            Ui.label(String.format(Locale.ROOT, "1 %s = %.4f %s", code, rate, cm.getBaseCurrency()), "list-row-text")));
        if (!missing.isEmpty()) {
            exchangeRatesContent.getChildren().add(Ui.wrapped("No rate for " + String.join(", ", missing)
                + " yet, so it's counted 1:1.", "bar-note", "bar-note-over"));
        }
    }

    @FXML
    private void handleEditExchangeRates() { ExchangeRatesDialog.open(state); }

    private String fmt(double amount) { return UIUtils.fmt(amount, state.getCurrencySymbol()); }

    private String signed(double amount) { return (amount < 0 ? "−" : "") + fmt(Math.abs(amount)); }
}
