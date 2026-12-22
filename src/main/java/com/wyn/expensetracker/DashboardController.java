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

/** The Overview: how the month is going, what needs attention, and what's coming up. */
public class DashboardController {

    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter SHORT_DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH);
    /** How far ahead "Coming up" looks. */
    private static final int UPCOMING_DAYS = 14;
    private static final int MAX_UPCOMING = 6;
    /** Notes shown before "Show more". */
    private static final int MAX_NOTES = 3;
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
    private Consumer<YearMonth> onSelectMonth = ym -> {};
    private String summaryText = "";
    private boolean showAllNotes = false;
    private boolean initialized = false;

    public void init(SharedState state) {
        this.state = state;
        showAllNotes = false;
        if (initialized) return;
        initialized = true;

        welcomeBox.getChildren().setAll(Ui.emptyState("Welcome",
            "Import a bank statement and everything is sorted into categories for you.",
            Ui.button("Import statements", "accent-button", () -> onGoToImport.run())));
        card(kpiInValue, "Salary and other payments into your account this month. Refunds and transfers from your own "
            + "accounts don't count as income.\nClick to see them.", () -> onShowType.accept(TransactionType.INCOME));
        card(kpiOutValue, "What you spent this month, after refunds. Money moved to your own accounts or savings "
            + "pockets isn't spending, so it's left out.\nClick to see it.", () -> onShowType.accept(TransactionType.SPENDING));
        card(kpiNetValue, "Money in minus money out for the month.\nClick to change your budgets and expected income.",
            this::handlePlan);
        card(kpiBalanceValue, "The closing balance on your most recent imported statement.\nClick to see your imports.",
            () -> onGoToImport.run());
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

    /** Opens the Transactions screen filtered to one category, across all months. */
    public void setOnShowCategory(Consumer<String> showCategory) { onShowCategory = showCategory; }

    /** Opens the Check-up screen. */
    public void setOnOpenCheckup(Runnable open) { onOpenCheckup = open; }

    /** Opens the month's income or spending on the Transactions screen. */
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

        YearMonth ym = state.getSelectedYearMonth();
        // Future months also include scheduled bills and typical spending.
        List<Expense> items = state.monthItemsWithProjection(ym);
        // Same source of truth as Analytics.
        Map<String, Double> byCategory = state.spendByCategory(items);
        double spent = byCategory.values().stream().mapToDouble(Double::doubleValue).sum();

        updateHeadline(ym, items, spent);
        updateAttention(ym, byCategory, spent);
        updateCategories(ym, byCategory, spent);
        updateTrendChart(ym);
        updateUpcoming();
        updateGoals();
        updateDebts();
        updateExchangeRates();
    }

    // ======================== HEADLINE NUMBERS ========================

    private void updateHeadline(YearMonth ym, List<Expense> items, double spent) {
        double income = state.incomeForMonth(ym);
        double actualIn = state.actualIncome(ym);
        double left = income - spent;
        boolean projected = ym.isAfter(YearMonth.now()) || (!state.monthHasImportedData(ym) && actualIn <= 0);

        kpiInValue.setText(fmt(income));
        long payments = state.expensesInMonth(ym).stream().filter(SharedState::isIncomeItem).count();
        kpiInSub.setText(payments > 0 ? payments + " payment" + (payments == 1 ? "" : "s") + " received"
            : income > 0 ? "Expected, not on a statement yet" : "Nothing received");

        kpiOutValue.setText(fmt(spent));
        kpiOutSub.setText(comparison(ym, items, spent, projected));

        kpiNetValue.setText(signed(left));
        colour(kpiNetValue, left >= 0 ? "kpi-good" : "kpi-bad");
        kpiNetSub.setText(leftOverNote(ym, items, income, spent));

        ImportRegistry registry = state.getImportRegistry();
        ImportRegistry.StatementRecord latest = registry == null ? null : registry.latestWithBalance();
        kpiBalanceValue.setText(latest == null ? "—" : signed(latest.closingBalance));
        colour(kpiBalanceValue, latest != null && latest.closingBalance < 0 ? "kpi-bad" : null);
        kpiBalanceSub.setText(latest == null ? "Shown once you import a statement"
            : "On " + latest.coverageEnd().format(DAY) + (latest.account != null ? " · " + latest.account : ""));

        int statements = registry == null ? 0 : registry.getStatements().size();
        overviewSubtitle.setText((projected ? "Projected from expected income, scheduled bills and typical spending. " : "")
            + (statements == 0 ? "Import a bank statement to see where your money goes."
                : "Based on " + statements + " imported statement" + (statements == 1 ? "" : "s") + "."));

        summaryText = ym.format(MONTH) + "\nMoney in: " + fmt(income) + "\nMoney out: " + fmt(spent)
            + "\nLeft over: " + signed(left) + (latest == null ? "" : "\nBalance: " + signed(latest.closingBalance)) + "\n";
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
        if (income <= 0) return spent > 0 ? "No income this month" : "";
        LocalDate today = LocalDate.now();
        boolean fresh = items.stream().anyMatch(e -> e.getRecurringId() == null
            && !e.getDate().isAfter(today) && e.getDate().isAfter(today.minusDays(FRESH_DAYS)));
        if (ym.equals(YearMonth.now()) && fresh) {
            double bills = state.upcomingBills(today.plusDays(1), ym.atEndOfMonth()).stream().mapToDouble(state::toBase).sum();
            double perDay = safePerDay(income, spent, bills, ym.lengthOfMonth() - today.getDayOfMonth() + 1);
            if (perDay > 0) return fmt(perDay) + " a day until month end" + (bills > 0 ? ", after bills" : "");
            if (income >= spent) return "Already spoken for by " + fmt(bills) + " in bills";
        }
        return income >= spent ? String.format("You kept %.0f%% of what came in", (income - spent) / income * 100)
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
    private void updateAttention(YearMonth ym, Map<String, Double> byCategory, double spent) {
        List<Node> notes = new ArrayList<>();
        addOverBudget(notes, byCategory);
        addCheckup(notes);
        addUncategorized(notes);
        addStatementProblems(notes);
        double payments = byCategory.getOrDefault(TransactionClassifier.PAYMENTS, 0.0);
        if (spent > 0 && payments / spent > 0.2) {
            notes.add(Ui.notice("info", String.format("%.0f%% of this month's spending is just “Payments”", payments / spent * 100),
                "Give the regular ones a category (rent, internet…) and the rest follow automatically.",
                Ui.button("Review", "secondary-button", () -> onShowCategory.accept(TransactionClassifier.PAYMENTS))));
        }
        for (Anomaly a : anomaliesToShow(state, ym)) {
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
        if (!stillCharging.isEmpty()) parts.add(stillCharging.get(0).payment().name() + " is still charging you");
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
        anomalies.removeIf(a -> a.getExpense() != null || state.getDismissedAnomalyKeys().contains(a.getDismissKey()));
        return anomalies;
    }

    // ======================== CATEGORIES ========================

    /** Horizontal bars, largest first, each with its share and (when set) its budget. */
    private void updateCategories(YearMonth ym, Map<String, Double> byCategory, double total) {
        Map<String, Double> budgets = state.getBudgets();
        double budgeted = 0, budgetedSpend = 0;
        for (Map.Entry<String, Double> b : budgets.entrySet()) {
            if (b.getValue() == null) continue;
            budgeted += b.getValue();
            budgetedSpend += byCategory.getOrDefault(b.getKey(), 0.0);
        }
        double left = budgeted - budgetedSpend;
        categorySummaryLabel.setText(budgeted <= 0 ? ""
            : left >= 0 ? fmt(left) + " of " + fmt(budgeted) + " budget left"
            : fmt(-left) + " over your " + fmt(budgeted) + " budget");

        List<Map.Entry<String, Double>> largestFirst = byCategory.entrySet().stream()
            .filter(e -> e.getValue() > 0.005)
            .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
            .toList();
        categoryBars.getChildren().clear();
        if (largestFirst.isEmpty()) {
            categoryBars.getChildren().add(Ui.label("No spending recorded for this month.", "empty-state-hint"));
            return;
        }
        double max = largestFirst.get(0).getValue();
        for (Map.Entry<String, Double> e : largestFirst) {
            categoryBars.getChildren().add(categoryRow(ym, e.getKey(), e.getValue(), total, max,
                Objects.requireNonNullElse(budgets.get(e.getKey()), 0.0)));
        }
    }

    private VBox categoryRow(YearMonth ym, String category, double spent, double total, double max, double budget) {
        // Relative to the budget when there is one, otherwise to the largest category.
        double used = budget > 0 ? spent / budget : 0;
        String fill = budget <= 0 ? null : used > 1 ? "bar-fill-over" : used >= 0.8 ? "bar-fill-near" : "bar-fill-ok";
        VBox row = Ui.barRow(category, fmt(spent), String.format("%.0f%%", spent / total * 100),
            budget > 0 ? used : spent / max, fill);
        if (budget > 0) {
            row.getChildren().add(Ui.label(used <= 1 ? fmt(budget - spent) + " left of " + fmt(budget)
                : fmt(spent - budget) + " over the " + fmt(budget) + " budget", "bar-note", used <= 1 ? "bar-note-ok" : "bar-note-over"));
        }
        Ui.clickable(row, () -> CategoryDetailDialog.show(state, category, ym, () -> onShowCategory.accept(category)));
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

    /** Six months of money in vs money out, ending at the selected month. */
    private void updateTrendChart(YearMonth end) {
        XYChart.Series<String, Number> in = new XYChart.Series<>();
        in.setName("Money in");
        XYChart.Series<String, Number> out = new XYChart.Series<>();
        out.setName("Money out");
        DateTimeFormatter label = DateTimeFormatter.ofPattern("MMM yy", Locale.ENGLISH);
        YearMonth now = YearMonth.now();
        Set<YearMonth> withData = new HashSet<>();
        for (Expense e : state.getExpenseList()) {
            if (e.getRecurringId() == null) withData.add(YearMonth.from(e.getDate()));
        }
        for (int i = 5; i >= 0; i--) {
            YearMonth ym = end.minusMonths(i);
            // Future months and months with no transactions would show misleading zeros.
            if (ym.isAfter(now) || !withData.contains(ym)) continue;
            String key = ym.format(label);
            in.getData().add(new XYChart.Data<>(key, state.actualIncome(ym)));
            out.getData().add(new XYChart.Data<>(key, Math.max(0, state.netSpendForMonth(ym))));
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
            String name = bill.getDescription() == null || bill.getDescription().isEmpty() ? bill.getCategory() : bill.getDescription();
            VBox text = new VBox(1, Ui.label(name, "list-row-text"),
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
            fmt(owed) + " owed · " + fmt(monthly) + " a month in repayments", "card-footer"));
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
