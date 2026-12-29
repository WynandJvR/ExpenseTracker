package com.wyn.expensetracker;

import javafx.collections.FXCollections;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The forecast's numbers, what it counts as a full month, and what it does without planned income. */
class ForecastTest {

    private static final YearMonth NOW = YearMonth.of(2026, 6);
    private final CurrencyManager cm = new CurrencyManager();
    @TempDir Path dir;

    private static double[] months(double... v) { return v; }

    private static Expense spend(double amount, String category, LocalDate date) { return new Expense(amount, category, date, "Shop"); }

    private static Expense income(double amount, LocalDate date) {
        Expense e = new Expense(amount, "Salary", date, "Pay");
        e.setIncome(true);
        return e;
    }

    private ProjectionEngine.ProjectionResult project(List<Expense> ledger, LocalDate knownUntil, RecurringExpense... scheduled) {
        ProjectionEngine.ProjectionInput input = new ProjectionEngine.ProjectionInput(ledger, List.of(scheduled), Map.of(), 0, Map.of(), cm);
        input.knownUntil = knownUntil;
        return new ProjectionEngine().project(input, NOW);
    }

    // ------------------------------------------------------------ the numbers

    @Test
    void steadySpendingStaysTheSameAndNeverGoesBelowNothing() {
        for (int ahead = 1; ahead <= 6; ahead++) assertEquals(1000, Forecaster.forecast(months(1000, 1000, 1000, 1000, 1000), ahead).expected(), 0.001);
        for (int ahead = 1; ahead <= 6; ahead++) {
            Forecaster.Range r = Forecaster.forecast(months(6000, 4000, 2000, 500, 0, 0), ahead);
            assertTrue(0 <= r.low() && r.low() <= r.expected() && r.expected() <= r.high(), r.toString());
        }
        assertEquals(Forecaster.Range.NONE, Forecaster.forecast(months(), 1));
        assertEquals(500, Forecaster.forecast(months(500), 1).expected(), 0.001);
    }

    @Test
    void aTrendIsFollowedButLevelsOff() {
        double[] growing = months(1000, 1100, 1200, 1300, 1400, 1500, 1600, 1700);
        double one = Forecaster.forecast(growing, 1).expected(), six = Forecaster.forecast(growing, 6).expected();
        assertTrue(one > 1450 && one < 1800, "" + one);
        assertTrue(six > one && six < 1700 + 6 * 100, "" + six);
    }

    /** One December that was expensive says nothing about the next: this used to double the forecast. */
    @Test
    void oneExpensiveMonthAYearAgoIsNotASeason() {
        double[] v = new double[12];
        Arrays.fill(v, 1000);
        v[0] = 5000;
        assertEquals(1000, Forecaster.forecast(v, 1).expected(), 100);
    }

    @Test
    void theRangeGrowsWithUnevenSpendingAndFurtherAhead() {
        double[] steady = new double[14], uneven = new double[14];
        for (int i = 0; i < 14; i++) {
            steady[i] = 1000;
            uneven[i] = i % 3 == 0 ? 2500 : 500;
        }
        Forecaster.Range s = Forecaster.forecast(steady, 1), u = Forecaster.forecast(uneven, 1), later = Forecaster.forecast(uneven, 6);
        assertTrue((s.high() - s.low()) / s.expected() < (u.high() - u.low()) / u.expected());
        assertTrue((later.high() - later.low()) / later.expected() > (u.high() - u.low()) / u.expected());
    }

    @Test
    void aPastForecastKnowsNothingOfWhatCameAfter() {
        double[] v = months(900, 1100, 1000, 1200, 1000, 800, 1300), changed = v.clone();
        changed[6] = 9000;
        List<Forecaster.Check> checks = Forecaster.check(v), same = Forecaster.check(changed);
        assertEquals(3, checks.size());
        for (int i = 0; i < checks.size(); i++) assertEquals(checks.get(i).forecast(), same.get(i).forecast());
        assertFalse(same.get(2).held());
    }

    @Test
    void missesOfSeveralMonthsPartlyCancelOut() {
        double three = Forecaster.together(List.of(100.0, 100.0, 100.0));
        assertTrue(three > Math.sqrt(3) * 100 && three < 300, "" + three);
        assertEquals(100, Forecaster.together(List.of(100.0)), 0.001);
    }

    // ------------------------------------------------------------ which months count

    private static List<Expense> twiceAMonth(int fromMonth, int toMonth) {
        List<Expense> ledger = new ArrayList<>();
        for (int m = fromMonth; m <= toMonth; m++) {
            ledger.add(spend(600, "Groceries", LocalDate.of(2026, m, 5)));
            ledger.add(spend(400, "Fuel", LocalDate.of(2026, m, 25)));
        }
        return ledger;
    }

    @Test
    void aMonthTheStatementsOnlyPartlyCoverDoesNotPullTheForecastDown() {
        List<Expense> ledger = twiceAMonth(1, 4);
        ledger.add(spend(600, "Groceries", LocalDate.of(2026, 5, 5)));
        ProjectionEngine.ProjectionResult r = project(ledger, LocalDate.of(2026, 5, 12));
        assertEquals(4, r.dataMonthsAvailable, "May isn't over in the statements");
        assertEquals(1000, r.monthProjections.get(0).projectedExpenses, 0.001);
        assertNull(r.thisMonth.knownUntil());
        assertEquals(1000, r.thisMonth.end().expected(), 0.001);
        assertEquals(5, project(ledger, LocalDate.of(2026, 5, 31)).dataMonthsAvailable, "now it is");
    }

    @Test
    void aFirstStatementThatStartsHalfwayIsLeftOut() {
        List<Expense> ledger = twiceAMonth(1, 5);
        ledger.remove(0); // starts on 25 January
        ledger.forEach(e -> e.setImportId("a"));
        ProjectionEngine.ProjectionResult r = project(ledger, LocalDate.of(2026, 5, 31));
        assertEquals(4, r.dataMonthsAvailable);
        assertEquals(1000, r.monthProjections.get(0).projectedExpenses, 0.001);
    }

    @Test
    void thisMonthEndsAtWhatIsSpentPlusWhatUsuallyStillComes() {
        List<Expense> ledger = twiceAMonth(1, 5);
        ledger.add(spend(900, "Groceries", LocalDate.of(2026, 6, 4)));
        RecurringExpense rent = new RecurringExpense(5000, "Housing", LocalDate.of(2026, 6, 28), "Rent", RecurrenceType.MONTHLY, null);
        ProjectionEngine.ThisMonth june = project(ledger, LocalDate.of(2026, 6, 10), rent).thisMonth;
        assertEquals(900, june.spent(), 0.001);
        assertEquals(900 + 400 + 5000, june.end().expected(), 0.001);
        assertTrue(june.end().low() >= 5900 && june.end().high() > june.end().expected());

        ledger.add(spend(400, "Fuel", LocalDate.of(2026, 6, 25)));
        assertEquals(1300, project(ledger, LocalDate.of(2026, 6, 30)).thisMonth.end().high(), 0.001, "nothing left to guess");
    }

    // ------------------------------------------------------------ income, what's left over, what changed

    @Test
    void incomeNobodyPlannedComesFromPastMonths() {
        List<Expense> ledger = twiceAMonth(1, 5);
        for (int m = 1; m <= 5; m++) ledger.add(income(3000, LocalDate.of(2026, m, 1)));
        ProjectionEngine.ProjectionResult r = project(ledger, null);
        ProjectionEngine.MonthProjection july = r.monthProjections.get(0), last = r.monthProjections.get(5);
        assertTrue(july.incomeEstimated);
        assertEquals(3000, july.projectedIncome, 0.001);
        assertEquals(2000, july.netSavings, 0.001);
        assertEquals(12000, last.leftOver.expected(), 0.001);
        assertTrue(last.leftOver.low() < 12000 && last.leftOver.high() > 12000);

        RecurringExpense salary = new RecurringExpense(3500, "Salary", LocalDate.of(2026, 6, 25), "Pay", RecurrenceType.MONTHLY, null);
        salary.setIncome(true);
        july = project(ledger, null, salary).monthProjections.get(0);
        assertFalse(july.incomeEstimated);
        assertEquals(3500, july.projectedIncome, 0.001);
        assertEquals(3500, july.income.low(), 0.001);
    }

    @Test
    void whatChangedNamesThePaymentBehindIt() {
        List<Expense> ledger = new ArrayList<>();
        for (int m = 1; m <= 5; m++) ledger.add(spend(1000, "Groceries", LocalDate.of(2026, m, 5)));
        ledger.add(0, spend(1000, "Groceries", LocalDate.of(2025, 12, 5)));
        Expense fridge = spend(3000, "Home", LocalDate.of(2026, 4, 9));
        ledger.add(fridge);
        List<ProjectionEngine.Change> changes = project(ledger, null).changes;
        assertEquals(1, changes.size(), "groceries stayed the same");
        assertEquals(1000, changes.get(0).difference(), 0.001);
        assertSame(fridge, changes.get(0).mostly());
    }

    @Test
    void repeatingPaymentsNobodyEnteredAreStillComingUp() {
        SharedState state = new SharedState(new ExpenseManager(), new FileStorage(dir.toString()),
            FXCollections.observableArrayList("Entertainment"), new HashMap<>(), null, null);
        LocalDate today = LocalDate.now(), lastCharge = today.minusDays(10);
        List<Expense> ledger = new ArrayList<>();
        for (int back = 5; back >= 0; back--) ledger.add(new Expense(199, "Entertainment", lastCharge.minusMonths(back), "Streamly Premium Subscription"));
        ledger.add(spend(50, "Groceries", today));
        state.getManager().addExpenses(ledger);
        state.syncExpenseList();
        List<Expense> due = state.upcomingBills(today.plusDays(1), today.plusDays(35));
        assertEquals(1, due.size());
        assertEquals(199, due.get(0).getAmount(), 0.001);
        assertEquals(lastCharge.plusMonths(1), due.get(0).getDate());
    }

    // ------------------------------------------------------------ bills are counted once

    private static Expense imported(Expense e) {
        e.setImportId("a");
        return e;
    }

    private SharedState state(List<Expense> ledger) {
        SharedState state = new SharedState(new ExpenseManager(), new FileStorage(dir.toString()),
            FXCollections.observableArrayList("Housing", "Groceries"), new HashMap<>(), null, null);
        state.getManager().addExpenses(ledger);
        state.syncExpenseList();
        return state;
    }

    @Test
    void puttingABillOnTheRecurringScreenDoesNotCountItTwice() {
        YearMonth now = YearMonth.now();
        List<Expense> ledger = new ArrayList<>();
        for (int back = 9; back >= 1; back--) {
            ledger.add(imported(new Expense(6000, "Housing", now.minusMonths(back).atDay(2), "Debit order Harbour Rentals")));
            ledger.add(imported(spend(2000, "Groceries", now.minusMonths(back).atDay(3))));
        }
        SharedState state = state(ledger);
        double before = state.currentProjection().monthProjections.get(1).projectedExpenses;
        assertEquals(8000, before, 1);

        Subscription rent = state.getCheckup().repeating().stream().map(Checkup.Item::payment).filter(p -> p.price() == 6000).findFirst().orElseThrow();
        state.getManager().addExpense(RecurringController.templateFrom(rent, state.getExpenseList()));
        state.syncExpenseList();
        state.syncRecurringList();
        ProjectionEngine.MonthProjection after = state.currentProjection().monthProjections.get(1);
        assertEquals(6000, after.projectedRecurringExpenses, 0.001);
        assertEquals(before, after.projectedExpenses, 1);
        assertEquals(after.projectedExpenses, state.netSpendForMonth(after.month), 0.01, "Overview agrees");
    }

    @Test
    void aBillPaidAFewDaysEarlyIsNotStillToCome() {
        List<Expense> ledger = twiceAMonth(1, 5);
        ledger.add(spend(1000, "Groceries", LocalDate.of(2026, 6, 3)));
        ledger.add(imported(new Expense(5000, "Housing", LocalDate.of(2026, 6, 9), "Rent")));
        ledger.forEach(ForecastTest::imported);
        RecurringExpense rent = new RecurringExpense(5000, "Housing", LocalDate.of(2026, 6, 12), "Rent", RecurrenceType.MONTHLY, null);
        ProjectionEngine.ThisMonth june = project(ledger, LocalDate.of(2026, 6, 10), rent).thisMonth;
        assertEquals(6000, june.spent(), 0.001);
        assertEquals(6000 + 400, june.end().expected(), 0.001);
    }

    @Test
    void aMonthNeverEndsBelowWhatIsAlreadySpent() {
        List<Expense> ledger = twiceAMonth(1, 5);
        ledger.add(spend(1000, "Groceries", LocalDate.of(2026, 6, 4)));
        ledger.add(spend(9000, "Home", LocalDate.of(2026, 6, 15))); // another account, or typed in
        for (LocalDate until : List.of(LocalDate.of(2026, 6, 8), LocalDate.of(2026, 5, 31))) {
            ProjectionEngine.ThisMonth june = project(ledger, until).thisMonth;
            assertEquals(10000, june.spent(), 0.001);
            assertTrue(june.end().low() >= 10000, june.toString());
            assertEquals(10400, june.end().expected(), 0.001, "the fuel on the 25th is still to come");
        }
    }

    @Test
    void aFewThingsTypedInDoNotMakeAMonthFullOnceThereAreStatements() {
        List<Expense> ledger = twiceAMonth(3, 5);
        ledger.forEach(ForecastTest::imported);
        ledger.add(spend(50, "Coffee", LocalDate.of(2026, 1, 10)));
        assertEquals(List.of(YearMonth.of(2026, 4), YearMonth.of(2026, 5)), project(ledger, null).months, "March starts on the 5th");
    }

    @Test
    void aMonthWithoutSpendingIsStillAMonth() {
        List<Expense> ledger = new ArrayList<>();
        for (int m = 1; m <= 5; m++) ledger.add(income(1000, LocalDate.of(2026, m, 1)));
        ProjectionEngine.ProjectionResult r = project(ledger, null);
        assertEquals(5, r.dataMonthsAvailable);
        assertEquals(1000, r.monthProjections.get(0).projectedIncome, 0.001);
        assertEquals(0, r.monthProjections.get(0).projectedExpenses, 0.001);
    }

    /** A bill put on the schedule later was known to no forecast at the time, so it can't make them look good. */
    @Test
    void schedulingABillAfterwardsDoesNotImproveTheTrackRecord() {
        List<Expense> ledger = twiceAMonth(1, 5);
        ledger.addAll(twiceAMonth(1, 5).stream().map(e -> spend(e.getAmount(), e.getCategory(), e.getDate().minusMonths(5))).toList());
        RecurringExpense levy = new RecurringExpense(12000, "Housing", LocalDate.of(2025, 9, 1), "Levy", RecurrenceType.QUARTERLY, null);
        List<Expense> withLevy = new ArrayList<>(ledger);
        for (LocalDate d : List.of(LocalDate.of(2025, 9, 1), LocalDate.of(2025, 12, 1), LocalDate.of(2026, 3, 1)))
            withLevy.add(new Expense(12000, "Housing", d, "Levy", levy.getId() + "|" + d, levy));
        assertEquals(project(ledger, null).past, project(withLevy, null, levy).past);
    }

    /** One company, two bills: only the one on the schedule leaves the everyday forecast. */
    @Test
    void anotherBillFromTheSameCompanyStaysInTheForecast() {
        YearMonth now = YearMonth.now();
        List<Expense> ledger = new ArrayList<>();
        for (int back = 9; back >= 1; back--) {
            ledger.add(imported(new Expense(800, "Housing", now.minusMonths(back).atDay(2), "Debit order Harbour Services")));
            ledger.add(imported(spend(2000, "Groceries", now.minusMonths(back).atDay(3))));
        }
        SharedState state = state(ledger);
        state.getManager().addExpense(new RecurringExpense(100, "Housing", now.plusMonths(1).atDay(2), "Harbour Services", RecurrenceType.MONTHLY, null));
        state.syncExpenseList();
        state.syncRecurringList();
        assertEquals(2900, state.currentProjection().monthProjections.get(0).projectedExpenses, 1);
    }

    /** The bank's own fees and payments the user hid aren't in the check-up, but can be put on the schedule. */
    @Test
    void aScheduledBillTheCheckupDoesNotListIsCountedOnceToo() {
        YearMonth now = YearMonth.now();
        List<Expense> ledger = new ArrayList<>();
        for (int back = 9; back >= 1; back--) {
            ledger.add(imported(new Expense(250, TransactionClassifier.BANK_FEES, now.minusMonths(back).atDay(2), "Monthly account fee")));
            ledger.add(imported(spend(2000, "Groceries", now.minusMonths(back).atDay(3))));
        }
        SharedState state = state(ledger);
        state.getManager().addExpense(new RecurringExpense(250, TransactionClassifier.BANK_FEES, now.plusMonths(1).atDay(2), "Monthly account fee", RecurrenceType.MONTHLY, null));
        state.syncExpenseList();
        state.syncRecurringList();
        assertEquals(2250, state.currentProjection().monthProjections.get(0).projectedExpenses, 1);
    }

    @Test
    void partOfAMonthAroundAGapIsNotAFullMonth() {
        List<Expense> ledger = new ArrayList<>();
        for (int m = 1; m <= 3; m++) ledger.addAll(List.of(spend(1500, "Groceries", LocalDate.of(2026, m, 2)), spend(1500, "Fuel", LocalDate.of(2026, m, 28))));
        ledger.add(spend(100, "Groceries", LocalDate.of(2026, 5, 28)));
        ledger.add(spend(100, "Groceries", LocalDate.of(2025, 11, 2)));
        ledger.forEach(ForecastTest::imported);
        ProjectionEngine.ProjectionResult r = project(ledger, LocalDate.of(2026, 5, 31));
        assertEquals(List.of(YearMonth.of(2026, 1), YearMonth.of(2026, 2), YearMonth.of(2026, 3)), r.months);
        assertEquals(3000, r.monthProjections.get(0).projectedExpenses, 0.001);
    }
}
