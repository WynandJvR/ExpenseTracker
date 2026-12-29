package com.wyn.expensetracker;

import javafx.collections.FXCollections;
import javafx.fxml.FXML;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.chart.*;
import javafx.scene.control.*;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import javafx.scene.Cursor;

import java.time.LocalDate;
import java.time.Month;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.*;
import java.util.stream.Collectors;

public class AnalyticsController {

    // --- FXML fields ---
    @FXML private Label periodLabel;
    @FXML private TabPane analyticsTabPane;
    @FXML private Label monthlyTrendSubtitle;
    @FXML private Label categoryGridSubtitle;
    @FXML private GridPane categoryGrid;
    @FXML private StackedBarChart<String, Number> monthlyTrendChart;
    @FXML private FlowPane trendChartLegend;
    @FXML private BarChart<String, Number> incomeVsExpensesChart;
    @FXML private BarChart<String, Number> budgetVsActualChart;
    @FXML private Label budgetVsActualSubtitle;
    @FXML private VBox budgetCard;
    @FXML private LineChart<Number, Number> cumulativeSpendingChart;
    @FXML private Label cumulativeSubtitle;
    @FXML private VBox yearCard;
    @FXML private Label yearTitle;
    @FXML private LineChart<String, Number> yearOverYearChart;
    @FXML private Tab projectionsTab;
    @FXML private Tab cashFlowTab;
    @FXML private VBox cashFlowContent;
    @FXML private VBox projectionsContent;
    @FXML private Label projExpenses;
    @FXML private Label projExpensesSubtitle;
    @FXML private Label projIncome;
    @FXML private Label projIncomeSubtitle;
    @FXML private Label projThisMonthTitle;
    @FXML private Label projThisMonth;
    @FXML private Label projThisMonthSubtitle;
    @FXML private Label projExpensesTitle;
    @FXML private Label projIncomeTitle;
    @FXML private Label projCumulativeSavings;
    @FXML private Label projCumulativeSubtitle;
    @FXML private VBox projForecastBox;
    @FXML private Label projMakeupTitle;
    @FXML private VBox projMakeupBox;
    @FXML private VBox projChangesCard;
    @FXML private VBox projChangesBox;
    @FXML private VBox projPastCard;
    @FXML private VBox projBalanceCard;
    @FXML private Label projPastLabel;
    @FXML private LineChart<String, Number> projPastChart;
    @FXML private Label projPeriodLabel;
    @FXML private Label projMethodLabel;
    @FXML private Label projNoDataLabel;
    @FXML private LineChart<String, Number> projOutlookChart;
    @FXML private AreaChart<String, Number> projBalanceChart;
    @FXML private StackedBarChart<String, Number> projCategoryChart;

    // --- Constants ---
    /** Most series/slices a category chart shows; beyond this it shows the top 7 plus "Other". */
    static final int MAX_SERIES = UIUtils.CATEGORY_COLORS.length;
    static final String OTHER = "Other";

    // --- State ---
    private SharedState state;
    private boolean initialized = false;

    /**
     * Colour slots for the session. The seven biggest categories of all time own slots 0..6
     * permanently, so a category keeps its colour when the period changes. Other categories
     * borrow a free slot when they make a chart's top seven and keep it while it stays free.
     */
    private final Map<String, Integer> permanentSlots = new HashMap<>();
    private final Map<String, Integer> borrowedSlots = new HashMap<>();

    private double toBase(Expense e) {
        return state.getCurrencyManager().toBase(e.getAmount(), e.getCurrency());
    }

    @FXML
    public void initialize() {
        // Empty — real setup in init(SharedState)
    }

    public void init(SharedState state) {
        this.state = state;
        // A profile switch re-inits: colour slots belong to the old profile's categories.
        permanentSlots.clear();
        borrowedSlots.clear();
        if (initialized) return;
        initialized = true;

        // Hover read-outs: point anywhere over a column/day to see every value there.
        java.util.function.Function<Double, String> money = this::fmt;
        String drill = "Click a coloured block to see its transactions";
        ChartHover.install(monthlyTrendChart, money, null, drill);
        ChartHover.install(incomeVsExpensesChart, money);
        ChartHover.install(budgetVsActualChart, money);
        ChartHover.install(cumulativeSpendingChart, money, d -> "Day " + d.intValue() + " of the month", null);
        ChartHover.install(yearOverYearChart, money);
        ChartHover.install(projOutlookChart, this::about);
        ChartHover.install(projPastChart, this::about);
        ChartHover.install(projBalanceChart, this::signedAbout);
        ChartHover.install(projCategoryChart, money);

        // Projections and Cash Flow tabs — lazy compute
        analyticsTabPane.getSelectionModel().selectedItemProperty().addListener((obs, oldTab, newTab) -> {
            if (newTab == projectionsTab && state.isProjectionsNeedUpdate()) {
                updateProjections();
            }
            if (newTab == cashFlowTab) {
                updateCashFlowCalendar();
            }
            describeTab();
            onTabChange.run();
        });
    }

    public void refresh() {
        updateCharts();
        Tab open = analyticsTabPane.getSelectionModel().getSelectedItem();
        if (open == cashFlowTab) updateCashFlowCalendar();
        if (open == projectionsTab) updateProjections();
    }

    // ======================== SPENDING, INCOME AND BUDGET ========================

    private static final DateTimeFormatter MONTH_YEAR = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);
    /** Months a chart or the table goes back to when the chosen dates are within one month, which has no trend. */
    private static final int TREND_MONTHS = 12;

    /** The dates the month-by-month charts cover, and the months in them that have transactions. */
    private record Span(Period period, List<YearMonth> months) {}

    private String monthsShown = "";
    private Runnable onTabChange = () -> {};

    /** Forecasts start from today, whatever dates are chosen. */
    boolean followsDates() { return analyticsTabPane.getSelectionModel().getSelectedItem() != projectionsTab; }

    void setOnTabChange(Runnable action) { onTabChange = action; }

    private void describeTab() {
        Tab open = analyticsTabPane.getSelectionModel().getSelectedItem();
        periodLabel.setText(open == projectionsTab ? "What the coming months may look like."
            : open == cashFlowTab ? "What went out and came in on each day." : monthsShown + ". Choose other dates at the top.");
    }

    private Span span() {
        SortedSet<YearMonth> known = state.monthsCounted();
        Period chosen = state.getPeriod();
        List<YearMonth> months = known.stream().filter(chosen::overlaps).toList();
        if (months.size() >= 2) return new Span(chosen, months);
        YearMonth end = state.getSelectedYearMonth();
        months = known.stream().filter(m -> !m.isAfter(end) && m.isAfter(end.minusMonths(TREND_MONTHS))).toList();
        return new Span(Period.months(end.minusMonths(TREND_MONTHS - 1), end), months);
    }

    private void updateCharts() {
        Span span = span();
        List<Expense> items = state.itemsIn(span.period()).stream()
            .filter(e -> state.countsAsSpend(e) || SharedState.isRefundCredit(e)).toList();
        boolean widened = !span.period().equals(state.getPeriod());
        monthsShown = widened ? "The 12 months up to " + state.getSelectedYearMonth().format(MONTH_YEAR) : span.period().toString();
        describeTab();

        updateMonthlyTrend(span, items);
        updateCategoryGrid(span, items);
        updateCumulativeSpendingChart(monthToFollow());
        updateIncomeVsExpensesChart(span);
        updateBudgetVsActualChart(span, items);
        updateYearOverYearChart(state.getSelectedYearMonth().getYear());
        state.setProjectionsNeedUpdate(true);
    }

    private static List<String> labels(List<YearMonth> months) {
        boolean oneYear = months.stream().map(YearMonth::getYear).distinct().count() <= 1;
        return months.stream().map(m -> shortName(m) + (oneYear ? "" : " " + String.format("%02d", m.getYear() % 100))).toList();
    }

    private static Map<YearMonth, List<Expense>> byMonth(List<Expense> items) {
        return items.stream().collect(Collectors.groupingBy(e -> YearMonth.from(e.getDate())));
    }

    private void updateMonthlyTrend(Span span, List<Expense> items) {
        List<String> months = labels(span.months());
        Map<YearMonth, List<Expense>> itemsOf = byMonth(items);
        Map<YearMonth, Map<String, Double>> amounts = state.netSpendByMonthAndCategory(items);

        // The top 7 categories + "Other" at most, so the stack stays readable. Only the grouping changes, not the sums.
        Map<String, Double> totals = state.spendByCategory(items);
        List<String> shown = shownCategories(totals), all = new ArrayList<>(shown);
        if (needsOther(totals, shown)) all.add(OTHER);
        Map<String, String> colors = colorsFor(all);
        monthlyTrendSubtitle.setText(months.isEmpty() ? "No spending on these dates." : all.contains(OTHER) && !shown.contains(OTHER)
            ? "The 7 largest categories; the rest are in Other. Click a block for its transactions." : "Click a block for its transactions.");

        // One series per category, biggest at the bottom of the stack, "Other" on top
        List<XYChart.Series<String, Number>> stack = new ArrayList<>();
        for (String category : all) {
            boolean rest = OTHER.equals(category) && !shown.contains(OTHER);
            XYChart.Series<String, Number> series = series(category);
            for (int i = 0; i < months.size(); i++) {
                YearMonth ym = span.months().get(i);
                String title = category + ", " + ym.format(MONTH_YEAR);
                XYChart.Data<String, Number> data = new XYChart.Data<>(months.get(i), fold(amounts.getOrDefault(ym, Map.of()), shown).getOrDefault(category, 0.0));
                data.nodeProperty().addListener((obs, was, node) -> {
                    if (node == null) return;
                    node.setStyle("-fx-bar-fill: " + colors.get(category) + ";");
                    if (data.getYValue().doubleValue() == 0) return;
                    node.setCursor(Cursor.HAND);
                    node.setOnMouseClicked(e -> DrillDownDialog.show(state, title, itemsOf.getOrDefault(ym, List.of()).stream()
                        .filter(x -> rest ? !shown.contains(x.getCategory()) : x.getCategory().equals(category)).toList()));
                });
                series.getData().add(data);
            }
            stack.add(series);
        }
        show(monthlyTrendChart, months, stack);
        monthlyTrendChart.setLegendVisible(false);
        trendChartLegend.getChildren().setAll(all.stream().map(c -> legendItem(c, colors.get(c))).toList());
    }

    /** What every category cost in every month, with its average and total. Years take the place of months when there are many. */
    private void updateCategoryGrid(Span span, List<Expense> items) {
        categoryGrid.getChildren().clear();
        categoryGrid.getColumnConstraints().clear();
        Map<String, Double> totals = state.spendByCategory(items);
        List<String> categories = totals.entrySet().stream().filter(e -> Math.abs(e.getValue()) > 0.005)
            .sorted(Map.Entry.<String, Double>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey())).map(Map.Entry::getKey).toList();
        boolean yearly = span.months().size() > TREND_MONTHS;
        categoryGridSubtitle.setText(categories.isEmpty() ? "No spending on these dates."
            : "Click an amount for its transactions, or a category for more about it." + (yearly ? " Choose a year to see its months." : ""));
        if (categories.isEmpty()) return;

        // Each column: its heading and the months it adds up.
        List<String> headings = yearly ? span.months().stream().map(m -> String.valueOf(m.getYear())).distinct().toList() : labels(span.months());
        List<List<YearMonth>> columns = yearly
            ? headings.stream().map(y -> span.months().stream().filter(m -> String.valueOf(m.getYear()).equals(y)).toList()).toList()
            : span.months().stream().map(List::of).toList();
        List<YearMonth> full = state.fullMonths(span.period());
        Map<YearMonth, Map<String, Double>> amounts = state.netSpendByMonthAndCategory(items);
        Map<YearMonth, List<Expense>> itemsOf = byMonth(items);

        ColumnConstraints name = new ColumnConstraints(96, 150, Double.MAX_VALUE);
        name.setHgrow(Priority.SOMETIMES);
        categoryGrid.getColumnConstraints().add(name);
        for (int i = 0; i < columns.size() + (full.size() >= 2 ? 2 : 1); i++) {
            ColumnConstraints c = new ColumnConstraints(44, 64, Double.MAX_VALUE);
            c.setHgrow(Priority.ALWAYS);
            categoryGrid.getColumnConstraints().add(c);
        }
        List<String> head = new ArrayList<>(List.of("Category"));
        head.addAll(headings);
        if (full.size() >= 2) head.add("A month");
        head.add("Total");
        for (int c = 0; c < head.size(); c++) categoryGrid.add(gridCell(head.get(c), c == 0, "grid-head"), c, 0);

        double[] sums = new double[columns.size()];
        double averages = 0;
        for (int r = 0; r < categories.size(); r++) {
            String category = categories.get(r);
            Label title = gridCell(category, true, "grid-name");
            Ui.clickable(title, () -> CategoryDetailDialog.show(state, category, span.period(), null));
            categoryGrid.add(title, 0, r + 1);
            for (int c = 0; c < columns.size(); c++) {
                List<YearMonth> in = columns.get(c);
                double amount = in.stream().mapToDouble(m -> amounts.getOrDefault(m, Map.of()).getOrDefault(category, 0.0)).sum();
                sums[c] += amount;
                Label cell = gridCell(Math.abs(amount) < 0.5 ? "–" : whole(amount), false, Math.abs(amount) < 0.5 ? "grid-none" : "grid-amount");
                if (Math.abs(amount) >= 0.5) {
                    String when = yearly ? headings.get(c) : in.get(0).format(MONTH_YEAR);
                    Ui.clickable(cell, () -> DrillDownDialog.show(state, category + ", " + when, in.stream()
                        .flatMap(m -> itemsOf.getOrDefault(m, List.of()).stream()).filter(e -> e.getCategory().equals(category)).toList()));
                    cell.setFocusTraversable(false); // hundreds of stops for the Tab key
                }
                categoryGrid.add(cell, c + 1, r + 1);
            }
            int last = columns.size() + 1;
            if (full.size() >= 2) {
                double average = full.stream().mapToDouble(m -> amounts.getOrDefault(m, Map.of()).getOrDefault(category, 0.0)).average().orElse(0);
                averages += average;
                categoryGrid.add(gridCell(whole(average), false, "grid-average"), last++, r + 1);
            }
            categoryGrid.add(gridCell(whole(totals.get(category)), false, "grid-total"), last, r + 1);
        }
        int bottom = categories.size() + 1, last = columns.size() + 1;
        categoryGrid.add(gridCell("Everything", true, "grid-sum"), 0, bottom);
        for (int c = 0; c < sums.length; c++) categoryGrid.add(gridCell(whole(sums[c]), false, "grid-sum"), c + 1, bottom);
        if (full.size() >= 2) categoryGrid.add(gridCell(whole(averages), false, "grid-sum"), last++, bottom);
        categoryGrid.add(gridCell(whole(totals.values().stream().mapToDouble(Double::doubleValue).sum()), false, "grid-sum"), last, bottom);
    }

    private static Label gridCell(String text, boolean left, String style) {
        Label l = Ui.label(text, "grid-cell", style);
        l.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE); // so the lines under a row meet
        l.setAlignment(left ? Pos.CENTER_LEFT : Pos.CENTER_RIGHT);
        if (!left) l.setMinWidth(Region.USE_PREF_SIZE);
        return l;
    }

    private static String whole(double amount) { return (amount <= -0.5 ? "−" : "") + String.format(Locale.US, "%,.0f", Math.abs(amount)); }

    private void updateIncomeVsExpensesChart(Span span) {
        XYChart.Series<String, Number> income = series("Money in"), spending = series("Money out");
        List<String> months = labels(span.months());
        Map<YearMonth, Double> spent = state.netSpendByMonth(state.itemsIn(span.period()));
        for (int i = 0; i < months.size(); i++) {
            YearMonth ym = span.months().get(i);
            Period part = span.period().contains(ym) ? Period.of(ym) : cut(span.period(), ym);
            income.getData().add(new XYChart.Data<>(months.get(i), state.incomeIn(part)));
            spending.getData().add(new XYChart.Data<>(months.get(i), spent.getOrDefault(ym, 0.0)));
        }
        show(incomeVsExpensesChart, months, List.of(income, spending));
    }

    /** The days of the month that are within the period. */
    private static Period cut(Period p, YearMonth ym) {
        LocalDate from = p.from() != null && p.from().isAfter(ym.atDay(1)) ? p.from() : ym.atDay(1);
        LocalDate to = p.to() != null && p.to().isBefore(ym.atEndOfMonth()) ? p.to() : ym.atEndOfMonth();
        return new Period(from, to);
    }

    /** Budgets are for a month, so a longer period is compared by its average month. */
    private void updateBudgetVsActualChart(Span span, List<Expense> items) {
        List<String> budgeted = state.getBudgets().entrySet().stream().filter(e -> e.getValue() != null && e.getValue() > 0)
            .map(Map.Entry::getKey).sorted().toList();
        Ui.show(budgetCard, !budgeted.isEmpty());
        if (budgeted.isEmpty()) return;

        YearMonth month = state.getPeriod().month(), now = YearMonth.now();
        List<Expense> compared = month != null ? state.itemsIn(state.getPeriod()) : completeMonthItems(items, now);
        long months = month != null ? 1 : monthsWithData(compared, now);
        Map<String, Double> spent = state.spendByCategory(compared);
        budgetVsActualSubtitle.setText(month != null ? month.format(MONTH_YEAR) : "An average month out of " + months);

        XYChart.Series<String, Number> budget = series("Budget"), actual = series("Spent");
        for (String category : budgeted) {
            double limit = state.getBudgets().get(category), amount = Math.max(0, spent.getOrDefault(category, 0.0)) / months;
            budget.getData().add(new XYChart.Data<>(category, limit));
            XYChart.Data<String, Number> data = new XYChart.Data<>(category, amount);
            data.nodeProperty().addListener((obs, was, node) -> {
                if (node != null) node.setStyle("-fx-bar-fill: " + (amount > limit ? "-c-bad" : "-c-good") + ";");
            });
            actual.getData().add(data);
        }
        show(budgetVsActualChart, budgeted, List.of(budget, actual));
    }

    /**
     * Number of months to average over: the months in {@code items} that actually have
     * data, excluding the current (partial) month unless it is the only one. At least 1.
     */
    static long monthsWithData(Collection<? extends Expense> items, YearMonth now) {
        Set<YearMonth> months = new HashSet<>();
        for (Expense e : items) {
            if (e != null && e.getDate() != null) months.add(YearMonth.from(e.getDate()));
        }
        if (months.size() > 1) months.remove(now);
        return Math.max(1, months.size());
    }

    /** Drops the current (partial) month's items unless that month is the only one with data. */
    static List<Expense> completeMonthItems(List<Expense> items, YearMonth now) {
        boolean hasOtherMonths = items.stream()
            .anyMatch(e -> e.getDate() != null && !YearMonth.from(e.getDate()).equals(now));
        if (!hasOtherMonths) return items;
        return items.stream()
            .filter(e -> e.getDate() != null && !YearMonth.from(e.getDate()).equals(now))
            .collect(Collectors.toList());
    }

    // ======================== THROUGH THE MONTH, YEAR AGAINST YEAR ========================

    /** The month chosen, or the last one in a longer period that has transactions to follow day by day. */
    private YearMonth monthToFollow() {
        Period chosen = state.getPeriod();
        if (chosen.month() != null) return chosen.month();
        return state.monthsWithTransactions().stream().filter(chosen::overlaps).reduce((a, b) -> b).orElse(state.getSelectedYearMonth());
    }

    private void updateCumulativeSpendingChart(YearMonth month) {
        cumulativeSubtitle.setText(month.format(MONTH_YEAR) + " against the month before");
        NumberAxis days = (NumberAxis) cumulativeSpendingChart.getXAxis();
        days.setAutoRanging(false);
        days.setLowerBound(1);
        days.setUpperBound(Math.max(month.lengthOfMonth(), month.minusMonths(1).lengthOfMonth()));
        days.setTickUnit(5);

        XYChart.Series<Number, Number> now = runningTotal(month), before = runningTotal(month.minusMonths(1));
        List<XYChart.Series<Number, Number>> lines = new ArrayList<>(List.of(now, before));
        double budget = state.getBudgets().values().stream().filter(Objects::nonNull).mapToDouble(Double::doubleValue).sum();
        if (budget > 0) {
            XYChart.Series<Number, Number> limit = new XYChart.Series<>();
            limit.setName("Budget");
            for (int day = 1; day <= days.getUpperBound(); day++) limit.getData().add(new XYChart.Data<>(day, budget));
            lines.add(limit);
        }
        cumulativeSpendingChart.setAnimated(false);
        cumulativeSpendingChart.setCreateSymbols(false);
        cumulativeSpendingChart.getData().setAll(lines);
    }

    /** Net spend up to each day, as far as it's known. The last day is the month's total. */
    private XYChart.Series<Number, Number> runningTotal(YearMonth month) {
        XYChart.Series<Number, Number> line = new XYChart.Series<>();
        line.setName(month.format(MONTH_YEAR));
        LocalDate until = state.knownUntil();
        List<Expense> items = state.expensesInMonth(month);
        double soFar = 0;
        for (int day = 1; day <= month.lengthOfMonth() && !month.atDay(day).isAfter(until); day++) {
            for (Expense e : items) {
                if (e.getDate().getDayOfMonth() == day) soFar += state.spendContribution(e);
            }
            line.getData().add(new XYChart.Data<>(day, soFar));
        }
        return line;
    }

    /** Hidden until there are transactions from the year before. */
    private void updateYearOverYearChart(int year) {
        SortedSet<YearMonth> known = state.monthsWithTransactions();
        boolean both = known.stream().anyMatch(m -> m.getYear() == year - 1) && known.stream().anyMatch(m -> m.getYear() == year);
        Ui.show(yearCard, both);
        if (!both) return;
        yearTitle.setText("Spending in " + year + " and " + (year - 1));
        List<String> months = Arrays.stream(Month.values()).map(m -> m.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)).toList();
        List<XYChart.Series<String, Number>> lines = new ArrayList<>();
        for (int y : new int[] {year, year - 1}) {
            XYChart.Series<String, Number> line = series(String.valueOf(y));
            for (YearMonth ym : known) {
                if (ym.getYear() == y) line.getData().add(new XYChart.Data<>(shortName(ym), state.netSpendForMonth(ym)));
            }
            lines.add(line);
        }
        show(yearOverYearChart, months, lines);
    }

    // ======================== CASH FLOW CALENDAR ========================

    private void updateCashFlowCalendar() {
        cashFlowContent.getChildren().clear();
        CashFlowCalendarView calendar = new CashFlowCalendarView(state);
        cashFlowContent.getChildren().add(calendar);
    }

    // ======================== PROJECTIONS ========================

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH);
    /** A payment this large next to a usual month is counted as a one-off, not as everyday spending. */
    private static final double LARGE = 0.15;
    private static final int MAX_CHANGES = 5;

    private void updateProjections() {
        state.setProjectionsNeedUpdate(false);
        ProjectionEngine.ProjectionResult result = state.currentProjection();

        boolean nothing = result.dataMonthsAvailable == 0 && state.getManager().getBaseRecurringExpenses().isEmpty();
        projNoDataLabel.setText(nothing ? "There's no full month to go by yet. Import your bank statements and the forecast appears here." : "");
        Ui.show(projNoDataLabel, nothing);
        Ui.show(projForecastBox, !nothing);
        if (nothing) return;

        ProjectionEngine.MonthProjection next = result.monthProjections.get(0);
        ProjectionEngine.MonthProjection last = result.monthProjections.get(result.monthProjections.size() - 1);
        ProjectionEngine.ThisMonth now = result.thisMonth;

        int full = result.dataMonthsAvailable;
        projPeriodLabel.setText("Forecast to " + monthName(last.month) + " " + last.month.getYear());
        projMethodLabel.setText((full == 0 ? "Based on your scheduled bills only, as there's no full month to go by yet."
            : "Based on " + full + " full month" + (full == 1 ? "" : "s") + (hasSchedule() ? " and your scheduled bills." : "."))
            + newestData() + (full == 0 ? "" : " What happens is usually within the range, but one large payment can fall outside it."));

        projThisMonthTitle.setText(monthName(now.month()) + " ends at about");
        projThisMonth.setText(about(now.end().expected()));
        boolean narrow = now.end().high() - now.end().low() < 1;
        projThisMonthSubtitle.setText((!narrow ? range(now.end()) : full >= 3 ? "Little is usually still to come" : "What's known and scheduled")
            + (now.spent() < 0.005 ? "" : "\n" + about(now.spent()) + " spent so far"));

        projExpensesTitle.setText("Spending in " + monthName(next.month));
        projExpenses.setText(about(next.projectedExpenses));
        double change = result.recentAverage <= 0 ? 0 : next.projectedExpenses / result.recentAverage - 1;
        String average = " your " + Math.min(6, full) + "-month average";
        projExpensesSubtitle.setText((full == 0 ? "Scheduled bills only" : about(next.optimisticExpenses) + " to " + about(next.pessimisticExpenses))
            + (full < 3 || result.recentAverage <= 0 ? "" : Math.abs(change) < 0.03 ? "\nAbout" + average
            : String.format(Locale.ENGLISH, "\n%.0f%% %s", Math.abs(change) * 100, change > 0 ? "above" : "below") + average));

        projIncomeTitle.setText("Income in " + monthName(next.month));
        projIncome.setText(about(next.projectedIncome));
        projIncomeSubtitle.setText(next.incomeEstimated ? range(next.income) + "\nGoing by past months"
            : next.projectedIncome > 0 ? "As you planned or scheduled it" : full == 0 ? "Shown after a full month, or once you plan it" : "None in past months, planned or scheduled");

        Forecaster.Range left = last.leftOver;
        boolean guess = full > 0; // before that, everyday spending would be missing from it
        projCumulativeSavings.setText(guess ? signedAbout(left.expected()) : "—");
        setExclusiveClass(projCumulativeSavings, !guess ? null : left.expected() >= 0 ? "kpi-good" : "kpi-bad", "kpi-good", "kpi-bad");
        projCumulativeSubtitle.setText(!guess ? "Shown after a full month" : signedAbout(left.low()) + " to " + signedAbout(left.high()) + "\nBy the end of " + monthName(last.month));

        updateProjectionOutlookChart(result);
        updateMakeup(next);
        updateChanges(result);
        updatePastForecasts(result);
        Ui.show(projBalanceCard, guess);
        updateLeftOverChart(result);
        updateProjectionCategoryChart(result);

        UIUtils.animateChartFadeIn(projOutlookChart);
        UIUtils.animateChartFadeIn(projPastChart);
        UIUtils.animateChartFadeIn(projBalanceChart);
        UIUtils.animateChartFadeIn(projCategoryChart);
    }

    private String newestData() {
        LocalDate until = state.knownUntil();
        return until.isBefore(LocalDate.now()) ? " Everything is in up to " + until.format(DAY) + "." : "";
    }

    private boolean hasSchedule() {
        return state.getManager().getBaseRecurringExpenses().stream().anyMatch(ProjectionEngine::isRecurringSpend);
    }

    private static String monthName(YearMonth ym) { return ym.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH); }

    private static String shortName(YearMonth ym) { return ym.getMonth().getDisplayName(TextStyle.SHORT, Locale.ENGLISH); }

    /** A forecast to the cent would claim more than anyone can know. */
    private String about(double amount) { return fmt(Math.rint(amount)).replaceFirst("[.,]00$", ""); }

    private String range(Forecaster.Range r) { return about(r.low()) + " to " + about(r.high()); }

    private String signedAbout(double amount) { return (amount < 0 ? "−" : "") + about(Math.abs(amount)); }

    private static XYChart.Series<String, Number> series(String name) {
        XYChart.Series<String, Number> series = new XYChart.Series<>();
        series.setName(name);
        return series;
    }

    private static void show(XYChart<String, Number> chart, List<String> months, List<XYChart.Series<String, Number>> series) {
        CategoryAxis axis = (CategoryAxis) chart.getXAxis();
        axis.setAnimated(false);
        chart.setAnimated(false);
        chart.getData().clear();
        axis.setAutoRanging(false);
        axis.setCategories(FXCollections.observableArrayList(months));
        chart.getData().addAll(series);
    }

    /** The last months as they were, then this one and the next six as forecast. */
    private void updateProjectionOutlookChart(ProjectionEngine.ProjectionResult result) {
        XYChart.Series<String, Number> income = series("Income"), spending = series("Spending"), low = series("Low end"), high = series("High end");
        List<String> months = new ArrayList<>();
        YearMonth now = result.thisMonth.month();
        for (int back = 5; back >= 1; back--) { // twelve months in all, so no name is there twice
            YearMonth ym = now.minusMonths(back);
            if (!result.months.contains(ym) && months.isEmpty()) continue; // from before the first statement
            months.add(shortName(ym));
            if (!result.months.contains(ym)) continue; // not all of it is known, so there's no point to draw
            income.getData().add(new XYChart.Data<>(shortName(ym), state.incomeForMonth(ym)));
            spending.getData().add(new XYChart.Data<>(shortName(ym), state.netSpendForMonth(ym)));
        }
        String current = shortName(now);
        months.add(current);
        spending.getData().add(new XYChart.Data<>(current, result.thisMonth.end().expected()));
        low.getData().add(new XYChart.Data<>(current, result.thisMonth.end().low()));
        high.getData().add(new XYChart.Data<>(current, result.thisMonth.end().high()));
        for (ProjectionEngine.MonthProjection mp : result.monthProjections) {
            String month = shortName(mp.month);
            months.add(month);
            income.getData().add(new XYChart.Data<>(month, mp.projectedIncome));
            spending.getData().add(new XYChart.Data<>(month, mp.projectedExpenses));
            low.getData().add(new XYChart.Data<>(month, mp.optimisticExpenses));
            high.getData().add(new XYChart.Data<>(month, mp.pessimisticExpenses));
        }
        show(projOutlookChart, months, List.of(income, spending, low, high));
    }

    /** Next month's spending in three parts: bills that repeat, large one-offs, and everything else. */
    private void updateMakeup(ProjectionEngine.MonthProjection next) {
        List<Expense> found = state.foundBills(next.month.atDay(1), next.month.atEndOfMonth());
        double foundTotal = Math.min(next.projectedVariableExpenses, found.stream().mapToDouble(state::toBase).sum());
        long scheduled = state.getManager().getUpcomingRecurring(next.month.atDay(1), next.month.atEndOfMonth()).stream()
            .filter(e -> !e.isIncome() && !e.isRefund() && !e.isExcluded()).count();
        double bills = next.projectedRecurringExpenses + foundTotal;

        LargePayments large = largePayments();
        double oneOffs = Math.min(next.projectedVariableExpenses - foundTotal, next.projectedVariableExpenses * large.share());
        double everyday = next.projectedExpenses - bills - oneOffs;

        projMakeupTitle.setText("What " + monthName(next.month) + " is made up of");
        long count = scheduled + found.size();
        double total = Math.max(0.01, next.projectedExpenses);
        projMakeupBox.getChildren().setAll(
            part("Bills that repeat", bills, total, count == 0 ? "None due" : count + (count == 1 ? " payment due" : " payments due")),
            part("Everyday spending", everyday, total, "Groceries, fuel, eating out and the like"),
            part("Large one-off payments", oneOffs, total, large.count() == 0 ? "None in the months behind this forecast"
                : large.count() + " in the past " + (large.months() == 1 ? "month" : large.months() + " months")
                    + ". Shown at their usual share of your spending: a month can have none, or several."));
    }

    private VBox part(String name, double amount, double total, String note) {
        VBox row = Ui.barRow(name, about(amount), String.format(Locale.ENGLISH, "%.0f%%", amount / total * 100), amount / total, null);
        row.getChildren().add(Ui.wrapped(note, "faint-text"));
        return row;
    }

    private record LargePayments(int count, int months, double share) {}

    /** Single payments that stand out next to a usual month, over the last year of full months. */
    private LargePayments largePayments() {
        List<YearMonth> months = state.currentProjection().months;
        List<YearMonth> year = months.subList(Math.max(0, months.size() - 12), months.size());
        if (year.isEmpty()) return new LargePayments(0, 0, 0);
        Set<Expense> repeating = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Checkup.Item item : state.getCheckup().repeating()) repeating.addAll(item.payment().charges());
        double average = year.stream().mapToDouble(state::netSpendForMonth).average().orElse(0), sum = 0, all = 0;
        List<Expense> large = new ArrayList<>();
        Map<String, Set<YearMonth>> monthsWith = new HashMap<>();
        for (YearMonth ym : year) {
            for (Expense e : state.expensesInMonth(ym)) {
                if (e.isIncome() || e.isRefund() || e.isExcluded() || e.getRecurringId() != null || state.coversRecurring(e)) continue;
                all += state.toBase(e);
                if (repeating.contains(e) || state.toBase(e) < LARGE * average) continue;
                large.add(e);
                monthsWith.computeIfAbsent(e.getCategory(), k -> new HashSet<>()).add(ym);
            }
        }
        // Something large that comes in most months, like one big monthly shop, is everyday spending.
        if (year.size() > 1) large.removeIf(e -> !TransactionClassifier.UNCATEGORIZED.equals(e.getCategory())
            && monthsWith.get(e.getCategory()).size() * 2 > year.size());
        for (Expense e : large) sum += state.toBase(e);
        return new LargePayments(large.size(), year.size(), all <= 0 ? 0 : sum / all);
    }

    private void updateChanges(ProjectionEngine.ProjectionResult result) {
        projChangesBox.getChildren().clear();
        Ui.show(projChangesCard, !result.changes.isEmpty());
        for (ProjectionEngine.Change c : result.changes.subList(0, Math.min(MAX_CHANGES, result.changes.size()))) {
            VBox text = new VBox(1, Ui.label(c.category(), "list-row-text"), Ui.label(about(c.before()) + " a month, now " + about(c.after())
                + (c.mostly() == null ? "" : ". Mostly one payment: " + state.title(c.mostly())), "faint-text"));
            text.setMinWidth(0);
            HBox.setHgrow(text, Priority.ALWAYS);
            Label amount = Ui.label((c.difference() > 0 ? "▲ " : "▼ ") + about(Math.abs(c.difference())), "list-row-amount");
            amount.setMinWidth(Region.USE_PREF_SIZE);
            HBox row = new HBox(12, text, amount);
            row.setAlignment(Pos.CENTER_LEFT);
            row.getStyleClass().add("list-row");
            projChangesBox.getChildren().add(row);
        }
    }

    /** How the same method would have done on the months that are over. */
    private void updatePastForecasts(ProjectionEngine.ProjectionResult result) {
        List<ProjectionEngine.PastForecast> past = result.past;
        Ui.show(projPastCard, past.size() >= 3);
        if (past.size() < 3) return;
        double off = 0, naive = 0, total = 0;
        int held = 0;
        for (ProjectionEngine.PastForecast p : past) {
            off += Math.abs(p.forecast().expected() - p.actual());
            naive += Math.abs(p.lastMonth() - p.actual());
            total += p.actual();
            if (p.forecast().low() <= p.actual() && p.actual() <= p.forecast().high()) held++;
        }
        projPastLabel.setText(String.format(Locale.ENGLISH, (hasSchedule() ? "Leaving out your scheduled bills: for" : "For")
            + " the last %d months, a forecast made from only the months before was off by %.0f%% on average. "
            + "Expecting the same as the month before was off by %.0f%%. What you spent was inside the range %d times out of %d.",
            past.size(), off / total * 100, naive / total * 100, held, past.size()));

        XYChart.Series<String, Number> actual = series("What you spent"), forecast = series("Forecast"), low = series("Low end"), high = series("High end");
        List<String> months = new ArrayList<>();
        for (ProjectionEngine.PastForecast p : past.subList(Math.max(0, past.size() - 12), past.size())) {
            String month = shortName(p.month()) + " " + p.month().getYear() % 100;
            months.add(month);
            actual.getData().add(new XYChart.Data<>(month, p.actual()));
            forecast.getData().add(new XYChart.Data<>(month, p.forecast().expected()));
            low.getData().add(new XYChart.Data<>(month, p.forecast().low()));
            high.getData().add(new XYChart.Data<>(month, p.forecast().high()));
        }
        show(projPastChart, months, List.of(forecast, actual, low, high));
    }

    /** Income less spending, added up. Not the bank balance: money moved between accounts changes that too. */
    private void updateLeftOverChart(ProjectionEngine.ProjectionResult result) {
        XYChart.Series<String, Number> low = series("Low"), expected = series("Expected"), high = series("High");
        List<String> months = new ArrayList<>();
        for (ProjectionEngine.MonthProjection mp : result.monthProjections) {
            String month = shortName(mp.month);
            months.add(month);
            low.getData().add(new XYChart.Data<>(month, mp.leftOver.low()));
            expected.getData().add(new XYChart.Data<>(month, mp.leftOver.expected()));
            high.getData().add(new XYChart.Data<>(month, mp.leftOver.high()));
        }
        show(projBalanceChart, months, List.of(low, expected, high));
    }

    // ======================== PROJECTION CATEGORY CHART ========================

    private void updateProjectionCategoryChart(ProjectionEngine.ProjectionResult result) {
        CategoryAxis xAxis = (CategoryAxis) projCategoryChart.getXAxis();
        NumberAxis yAxis = (NumberAxis) projCategoryChart.getYAxis();
        xAxis.setAnimated(false);
        projCategoryChart.setAnimated(false);
        projCategoryChart.getData().clear();

        // Use first month projection for category breakdown
        ProjectionEngine.MonthProjection first = result.monthProjections.get(0);

        // Categories sorted by total descending; top 7 + "Other" at most
        Map<String, Double> totals = new HashMap<>();
        first.categoryBreakdown.forEach((cat, v) -> { if (v > 0) totals.put(cat, v); });
        if (totals.isEmpty()) return;
        List<String> shown = shownCategories(totals);
        Map<String, Double> recurringByCat = fold(first.categoryRecurring, shown);
        Map<String, Double> variableByCat = fold(first.categoryVariable, shown);
        List<String> labels = new ArrayList<>(shown);
        if (needsOther(totals, shown)) labels.add(OTHER);

        // Two series: Recurring and Variable (colours from .proj-category-chart in styles.css)
        XYChart.Series<String, Number> recurringSeries = new XYChart.Series<>();
        recurringSeries.setName("Bills");
        XYChart.Series<String, Number> variableSeries = new XYChart.Series<>();
        variableSeries.setName("Everything else");

        for (String cat : labels) {
            recurringSeries.getData().add(new XYChart.Data<>(cat, recurringByCat.getOrDefault(cat, 0.0)));
            variableSeries.getData().add(new XYChart.Data<>(cat, variableByCat.getOrDefault(cat, 0.0)));
        }

        xAxis.setAutoRanging(false);
        xAxis.setCategories(FXCollections.observableArrayList(labels));
        projCategoryChart.getData().addAll(Arrays.asList(recurringSeries, variableSeries));
    }

    public int getSelectedTabIndex() {
        return analyticsTabPane.getSelectionModel().getSelectedIndex();
    }

    public void selectTab(int index) {
        if (index >= 0 && index < analyticsTabPane.getTabs().size()) {
            analyticsTabPane.getSelectionModel().select(index);
        }
    }

    private String fmt(double amount) {
        return UIUtils.fmt(amount, state.getCurrencySymbol());
    }

    // ======================== CATEGORY FOLDING + COLOURS ========================

    /**
     * Categories a chart shows individually, largest first. Up to {@link #MAX_SERIES} are shown
     * as-is; with more, only the top seven are kept and the rest fold into "Other".
     */
    static List<String> shownCategories(Map<String, Double> totals) {
        List<String> ranked = totals.entrySet().stream()
            .filter(e -> e.getValue() != null && e.getValue() > 0)
            .sorted(Map.Entry.<String, Double>comparingByValue().reversed()
                .thenComparing(Map.Entry.comparingByKey()))
            .map(Map.Entry::getKey)
            .collect(Collectors.toList());
        if (ranked.size() <= MAX_SERIES) return ranked;
        return ranked.stream().filter(c -> !OTHER.equals(c))
            .limit(MAX_SERIES - 1).collect(Collectors.toList());
    }

    /** True when {@code shown} does not cover every category in {@code totals}, one with only a refund included. */
    static boolean needsOther(Map<String, Double> totals, List<String> shown) {
        return totals.entrySet().stream()
            .anyMatch(e -> e.getValue() != null && e.getValue() != 0 && !shown.contains(e.getKey()));
    }

    /** Folds a category→amount map onto the shown categories plus "Other". */
    static Map<String, Double> fold(Map<String, Double> amounts, Collection<String> shown) {
        Map<String, Double> out = new LinkedHashMap<>();
        amounts.forEach((cat, amt) -> out.merge(shown.contains(cat) ? cat : OTHER, amt, Double::sum));
        return out;
    }

    private void ensurePermanentSlots() {
        if (!permanentSlots.isEmpty() || state == null) return;
        List<Expense> spend = state.getExpenseList().stream()
            .filter(e -> state.countsAsSpend(e) || SharedState.isRefundCredit(e))
            .collect(Collectors.toList());
        List<String> ranked = state.spendByCategory(spend).entrySet().stream()
            .filter(e -> e.getValue() > 0 && !OTHER.equals(e.getKey()))
            .sorted(Map.Entry.<String, Double>comparingByValue().reversed()
                .thenComparing(Map.Entry.comparingByKey()))
            .limit(MAX_SERIES - 1)
            .map(Map.Entry::getKey)
            .collect(Collectors.toList());
        for (int i = 0; i < ranked.size(); i++) permanentSlots.put(ranked.get(i), i);
    }

    /**
     * Distinct colours for categories drawn together in one chart (at most eight). The colour
     * follows the category, not its rank in the chart; "Other" is always neutral grey.
     */
    private Map<String, String> colorsFor(List<String> shown) {
        ensurePermanentSlots();
        String[] palette = UIUtils.CATEGORY_COLORS;
        Map<String, String> out = new HashMap<>();
        Set<Integer> used = new HashSet<>();
        for (String c : shown) {
            Integer slot = permanentSlots.get(c);
            if (slot != null) { out.put(c, palette[slot]); used.add(slot); }
        }
        for (String c : shown) {
            if (out.containsKey(c) || OTHER.equals(c)) continue;
            Integer slot = borrowedSlots.get(c);
            if (slot != null && used.add(slot)) out.put(c, palette[slot]);
        }
        for (String c : shown) {
            if (out.containsKey(c) || OTHER.equals(c)) continue;
            // Prefer the slot no permanent category owns, then any slot free in this chart.
            int slot = -1;
            for (int i = palette.length - 1; i >= 0 && slot < 0; i--) {
                if (!used.contains(i) && !permanentSlots.containsValue(i)) slot = i;
            }
            for (int i = 0; i < palette.length && slot < 0; i++) {
                if (!used.contains(i)) slot = i;
            }
            if (slot < 0) { out.put(c, UIUtils.getCategoryColor(c)); continue; }
            used.add(slot);
            borrowedSlots.put(c, slot);
            out.put(c, palette[slot]);
        }
        out.put(OTHER, UIUtils.OTHER_COLOR);
        return out;
    }

    /** Small legend entry: colour swatch plus category name. */
    private static HBox legendItem(String name, String color) {
        javafx.scene.shape.Rectangle swatch = new javafx.scene.shape.Rectangle(10, 10);
        swatch.setFill(javafx.scene.paint.Color.web(color));
        swatch.setArcWidth(4);
        swatch.setArcHeight(4);
        Label lbl = new Label(name);
        lbl.getStyleClass().add("chart-legend-label");
        HBox item = new HBox(6, swatch, lbl);
        item.setAlignment(Pos.CENTER_LEFT);
        return item;
    }

    /** Swaps one of a set of mutually exclusive style classes on a node. */
    private static void setExclusiveClass(Node node, String cls, String... all) {
        node.getStyleClass().removeAll(all);
        if (cls != null) node.getStyleClass().add(cls);
    }
}
