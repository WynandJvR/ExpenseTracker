package com.wyn.expensetracker;

import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.scene.Node;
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
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Choosing any dates for Overview and Transactions, and the totals that go with them. */
class TransactionDatesTest {

    @BeforeAll
    static void startToolkit() {
        try {
            Platform.startup(() -> {});
        } catch (IllegalStateException alreadyRunning) {
            // started by another test
        }
    }

    @Test
    void totalsFollowTheChosenDates(@TempDir Path dir) throws Exception {
        FutureTask<Void> test = new FutureTask<>(() -> {
            ExpenseManager manager = new ExpenseManager();
            SharedState state = new SharedState(manager, new FileStorage(dir.toString()),
                FXCollections.observableArrayList("Groceries"), new HashMap<>(), null, null);
            manager.addExpenses(List.of(
                new Expense(100, "Groceries", LocalDate.of(2026, 1, 14), "Corner Shop"),
                new Expense(200, "Groceries", LocalDate.of(2026, 1, 15), "Corner Shop"),
                new Expense(400, "Groceries", LocalDate.of(2026, 2, 10), "Corner Shop"),
                new Expense(800, "Groceries", LocalDate.of(2026, 3, 10), "Corner Shop"),
                new Expense(1600, "Groceries", LocalDate.of(2026, 3, 11), "Corner Shop")));
            state.syncExpenseList();
            state.setSelectedYearMonth(YearMonth.of(2026, 2));

            FXMLLoader loader = new FXMLLoader(ExpensesController.class.getResource("ExpensesView.fxml"));
            Parent view = loader.load();
            ExpensesController screen = loader.getController();
            screen.init(state, new TransactionActions(state));
            screen.refresh();
            Label summary = (Label) loader.getNamespace().get("viewSummaryLabel");
            Label total = (Label) loader.getNamespace().get("viewTotalLabel");
            assertNotNull(view);
            assertEquals("February 2026 · 1 transaction", summary.getText());

            state.setPeriod(new Period(LocalDate.of(2026, 1, 15), LocalDate.of(2026, 3, 10)));
            screen.refresh();
            assertEquals("15 Jan 2026 – 10 Mar 2026 · 3 transactions", summary.getText());
            assertEquals(UIUtils.fmt(1400, state.getCurrencySymbol()) + " out", total.getText());

            state.setPeriod(new Period(LocalDate.of(2026, 1, 15), null));
            screen.refresh();
            assertEquals(4, screen.getTableItems().size(), "no end date means everything since");
            assertTrue(summary.getText().startsWith("Since 15 Jan 2026"), summary.getText());
            return null;
        });
        Platform.runLater(test);
        test.get(30, TimeUnit.SECONDS);
    }

    @Test
    void aBillThatIsOnTheStatementIsListedOnce(@TempDir Path dir) throws Exception {
        onFx(() -> {
            YearMonth last = YearMonth.now().minusMonths(1);
            ExpenseManager manager = new ExpenseManager();
            SharedState state = state(manager, dir);
            manager.addExpense(new RecurringExpense(1450, "Insurance", last.atDay(1), "Harbour Insurance", RecurrenceType.MONTHLY, null));
            Expense paid = new Expense(1450, "Insurance", last.atDay(1), "DEBIT ORDER HARBOUR INSURANCE 88172");
            paid.setImportId("s1");
            manager.addExpense(paid);
            state.syncExpenseList();
            state.setSelectedYearMonth(last);

            FXMLLoader loader = new FXMLLoader(ExpensesController.class.getResource("ExpensesView.fxml"));
            loader.load();
            ExpensesController screen = loader.getController();
            screen.init(state, new TransactionActions(state));
            screen.refresh();
            assertEquals(List.of(paid), List.copyOf(screen.getTableItems()));

            Expense refund = new Expense(300, "Travel", last.atDay(9), "Sky Travel");
            refund.setRefund(true);
            manager.addExpense(refund);
            state.syncExpenseList();
            screen.refresh();
            String sign = state.getCurrencySymbol();
            assertEquals(UIUtils.fmt(1150, sign) + " out", ((Label) loader.getNamespace().get("viewTotalLabel")).getText());
            assertEquals(1150, state.netSpend(state.itemsIn(state.getPeriod())), 0.001, "and on the Overview");
            return null;
        });
    }

    /** "How much rent did I pay this year": the year on the Overview is the sum of its months, by category and by who was paid. */
    @Test
    void aYearIsTheSumOfItsMonths(@TempDir Path dir) throws Exception {
        onFx(() -> {
            ExpenseManager manager = new ExpenseManager();
            SharedState state = state(manager, dir);
            List<Expense> all = new ArrayList<>();
            for (int m = 1; m <= 12; m++) {
                all.add(new Expense(8000, "Payments", LocalDate.of(2025, m, 1), "RENT"));
                all.add(new Expense(100 * m, "Groceries", LocalDate.of(2025, m, 9), "Corner Shop"));
                Expense pay = new Expense(20000, "Salary", LocalDate.of(2025, m, 25), "Pay");
                pay.setIncome(true);
                all.add(pay);
            }
            all.add(new Expense(9999, "Payments", LocalDate.of(2024, 12, 31), "RENT"));
            manager.addExpenses(all);
            state.syncExpenseList();

            state.setPeriod(Period.year(2025));
            double months = 0, income = 0;
            for (int m = 1; m <= 12; m++) {
                months += state.netSpend(state.itemsIn(Period.of(YearMonth.of(2025, m))));
                income += state.incomeIn(Period.of(YearMonth.of(2025, m)));
            }
            assertEquals(months, state.netSpend(state.itemsIn(state.getPeriod())), 0.001);
            assertEquals(income, state.incomeIn(state.getPeriod()), 0.001);
            assertEquals(12, state.fullMonths(state.getPeriod()).size());

            FXMLLoader loader = new FXMLLoader(DashboardController.class.getResource("DashboardView.fxml"));
            loader.load();
            DashboardController screen = loader.getController();
            screen.init(state);
            screen.refresh();
            assertEquals(UIUtils.fmt(103800, state.getCurrencySymbol()), ((Label) loader.getNamespace().get("kpiOutValue")).getText());
            assertEquals("About " + UIUtils.fmt(8650, state.getCurrencySymbol()) + " a month", ((Label) loader.getNamespace().get("kpiOutSub")).getText());
            ((ToggleButton) loader.getNamespace().get("byShop")).setSelected(true);
            String first = ((VBox) loader.getNamespace().get("categoryBars")).getChildren().get(0).lookupAll(".label").stream()
                .map(n -> ((Label) n).getText()).toList().toString();
            FXMLLoader analytics = new FXMLLoader(AnalyticsController.class.getResource("AnalyticsView.fxml"));
            analytics.load();
            AnalyticsController charts = analytics.getController();
            charts.init(state);
            charts.refresh();
            List<Node> cells = ((GridPane) analytics.getNamespace().get("categoryGrid")).getChildren();
            assertEquals("103,800", ((Label) cells.get(cells.size() - 1)).getText(), "the table adds up to the same total");
            assertEquals("8,650", ((Label) cells.get(cells.size() - 2)).getText());
            assertTrue(first.contains("RENT") && first.contains(UIUtils.fmt(96000, state.getCurrencySymbol())), first);
            return null;
        });
    }

    /** A planned bill after the last statement is part of the year's total, so its month has to be listed too. */
    @Test
    void theMonthsListedAddUpToTheTotalWithPlannedBills(@TempDir Path dir) throws Exception {
        onFx(() -> {
            YearMonth now = YearMonth.now();
            ExpenseManager manager = new ExpenseManager();
            SharedState state = state(manager, dir);
            Expense paid = new Expense(500, "Groceries", now.minusMonths(2).atDay(5), "Corner Shop");
            paid.setImportId("s1");
            manager.addExpense(paid);
            manager.addExpense(new RecurringExpense(8000, "Rent", now.minusMonths(1).atDay(1), "Rent", RecurrenceType.MONTHLY, null));
            state.syncExpenseList();
            state.setPeriod(Period.months(now.minusMonths(2), now));
            assertEquals(List.of(now.minusMonths(2), now.minusMonths(1), now), List.copyOf(state.monthsCounted()));
            double months = 0;
            for (YearMonth ym : state.monthsCounted()) months += state.netSpendForMonth(ym);
            assertEquals(16500, months, 0.001);
            assertEquals(months, state.netSpend(state.itemsIn(state.getPeriod())), 0.001);
            return null;
        });
    }

    @Test
    void periodsAreNamedAndSteppedByTheirOwnLength() {
        assertEquals("2026", Period.year(2026).toString());
        assertEquals(Period.year(2025), Period.year(2026).step(-1));
        assertEquals(Period.of(YearMonth.of(2027, 1)), Period.of(YearMonth.of(2026, 12)).step(1));
        Period quarter = Period.months(YearMonth.of(2026, 1), YearMonth.of(2026, 3));
        assertEquals("Jan 2026 – Mar 2026", quarter.toString());
        assertEquals(Period.months(YearMonth.of(2025, 10), YearMonth.of(2025, 12)), quarter.step(-1));
        Period days = new Period(LocalDate.of(2026, 1, 5), LocalDate.of(2026, 1, 11));
        assertEquals(new Period(LocalDate.of(2026, 1, 12), LocalDate.of(2026, 1, 18)), days.step(1));
        assertEquals(Period.ALL, Period.ALL.step(1));

        YearMonth now = YearMonth.of(2026, 6);
        assertEquals(now, Period.year(2026).lastMonth(now), "not a month still to come");
        assertEquals(YearMonth.of(2025, 12), Period.year(2025).lastMonth(now));
        assertEquals(YearMonth.of(2026, 9), Period.of(YearMonth.of(2026, 9)).lastMonth(now), "a month chosen on purpose");
        assertEquals(now, Period.ALL.lastMonth(now));
    }

    private static SharedState state(ExpenseManager manager, Path dir) {
        return new SharedState(manager, new FileStorage(dir.toString()), FXCollections.observableArrayList("Groceries"), new HashMap<>(), null, null);
    }

    private static void onFx(Callable<Void> work) throws Exception {
        FutureTask<Void> test = new FutureTask<>(work);
        Platform.runLater(test);
        test.get(30, TimeUnit.SECONDS);
    }

    @Test
    void datesPickedTheWrongWayRoundStillWork() {
        Period p = new Period(LocalDate.of(2026, 3, 10), LocalDate.of(2026, 1, 15));
        assertTrue(p.contains(LocalDate.of(2026, 1, 15)));
        assertTrue(p.contains(LocalDate.of(2026, 3, 10)));
        assertFalse(p.contains(LocalDate.of(2026, 3, 11)));
    }
}
