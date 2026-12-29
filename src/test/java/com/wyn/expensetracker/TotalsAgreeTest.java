package com.wyn.expensetracker;

import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.fxml.FXMLLoader;
import javafx.scene.Node;
import javafx.scene.chart.XYChart;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.VBox;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Whatever is bought and returned, every screen says the same, and it's what went out minus what came back. */
class TotalsAgreeTest {

    private static final List<String> CATEGORIES = List.of("Shopping", "Payments", "Groceries", "Travel", "Health", "Home", "Fuel", "Pets", "Games", "Tax");

    @BeforeAll
    static void initToolkit() {
        try {
            Platform.startup(() -> {});
        } catch (IllegalStateException alreadyRunning) {
            // Another test class started it.
        }
    }

    @Test
    void everyScreenAddsUpToWhatTheBankSays(@TempDir Path dir) throws Exception {
        FutureTask<Void> test = new FutureTask<>(() -> {
            for (int seed = 0; seed < 12; seed++) check(new Random(seed), dir.resolve("s" + seed));
            return null;
        });
        Platform.runLater(test);
        test.get(60, TimeUnit.SECONDS);
    }

    private static void check(Random random, Path dir) throws Exception {
        java.nio.file.Files.createDirectories(dir);
        ExpenseManager manager = new ExpenseManager();
        SharedState state = new SharedState(manager, new FileStorage(dir.toString()), FXCollections.observableArrayList(CATEGORIES), new HashMap<>(), null, null);
        Map<YearMonth, Long> cents = new HashMap<>(); // added up here, without any of the app's own code
        List<Expense> all = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            LocalDate day = LocalDate.of(2025, 1, 1).plusDays(random.nextInt(365));
            long amount = 1 + random.nextInt(300_000);
            Expense e = new Expense(amount / 100.0, CATEGORIES.get(random.nextInt(CATEGORIES.size())), day, "Shop " + (char) ('A' + random.nextInt(20)));
            int kind = random.nextInt(10);
            if (kind < 3) e.setRefund(true);
            else if (kind == 3) e.setIncome(true);
            else if (kind == 4) e.setExcluded(true);
            all.add(e);
            if (kind != 3 && kind != 4) cents.merge(YearMonth.from(day), kind < 3 ? -amount : amount, Long::sum);
        }
        manager.addExpenses(all);
        state.syncExpenseList();

        for (YearMonth ym : cents.keySet()) {
            state.setPeriod(Period.of(ym));
            screensSay(state, cents.get(ym) / 100.0);
        }
        state.setPeriod(Period.year(2025));
        double year = cents.values().stream().mapToLong(Long::longValue).sum() / 100.0;
        screensSay(state, year);

        FXMLLoader analytics = load("AnalyticsView.fxml");
        AnalyticsController charts = analytics.getController();
        charts.init(state);
        charts.refresh();
        XYChart<?, Number> stack = get(analytics, "monthlyTrendChart");
        assertEquals(year, stack.getData().stream().flatMap(s -> s.getData().stream()).mapToDouble(d -> d.getYValue().doubleValue()).sum(), 0.01, "stacked bars");
        List<Node> cells = TotalsAgreeTest.<GridPane>get(analytics, "categoryGrid").getChildren();
        String corner = ((Label) cells.get(cells.size() - 1)).getText();
        assertEquals(year, Double.parseDouble(corner.replace(",", "").replace("−", "-")), 0.51, "table");
        XYChart<Number, Number> through = get(analytics, "cumulativeSpendingChart");
        var line = through.getData().get(0).getData();
        assertEquals(cents.get(state.monthsWithTransactions().last()) / 100.0, line.get(line.size() - 1).getYValue().doubleValue(), 0.01, "through the month");
    }

    private static void screensSay(SharedState state, double spent) throws Exception {
        String sign = state.getCurrencySymbol(), amount = UIUtils.fmt(Math.abs(spent), sign);
        FXMLLoader overview = load("DashboardView.fxml");
        DashboardController screen = overview.getController();
        screen.init(state);
        screen.refresh();
        assertEquals((spent < 0 ? "−" : "") + amount, TotalsAgreeTest.<Label>get(overview, "kpiOutValue").getText());
        assertEquals(spent, rows(overview, sign), 0.02, "categories");
        TotalsAgreeTest.<ToggleButton>get(overview, "byShop").setSelected(true);
        VBox bars = get(overview, "categoryBars");
        if (bars.getChildren().get(bars.getChildren().size() - 1) instanceof javafx.scene.control.Button more) more.fire();
        assertEquals(spent, rows(overview, sign), 0.02, "shops and people");

        FXMLLoader list = load("ExpensesView.fxml");
        ExpensesController transactions = list.getController();
        transactions.init(state, new TransactionActions(state));
        transactions.refresh();
        String total = TotalsAgreeTest.<Label>get(list, "viewTotalLabel").getText();
        assertTrue(total.endsWith(amount + (spent < 0 ? " refunded" : " out")), total + " should say " + spent);
    }

    /** The amounts next to the bars, added up. */
    private static double rows(FXMLLoader overview, String sign) {
        return TotalsAgreeTest.<VBox>get(overview, "categoryBars").getChildren().stream().flatMap(row -> row.lookupAll(".bar-amount").stream())
            .map(n -> ((Label) n).getText().replace(sign, "").replace(",", "").replace("−", "-")).mapToDouble(Double::parseDouble).sum();
    }

    private static FXMLLoader load(String view) throws Exception {
        FXMLLoader loader = new FXMLLoader(TotalsAgreeTest.class.getResource(view));
        loader.load();
        return loader;
    }

    @SuppressWarnings("unchecked")
    private static <T> T get(FXMLLoader loader, String id) { return (T) loader.getNamespace().get(id); }
}
