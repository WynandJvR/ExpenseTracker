package com.wyn.expensetracker;

import javafx.collections.FXCollections;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class UsualSpendTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 6, 20);

    @TempDir Path dir;

    private SharedState state(List<Expense> ledger) {
        ExpenseManager manager = new ExpenseManager();
        SharedState state = new SharedState(manager, new FileStorage(dir.toString()),
            FXCollections.observableArrayList(), new HashMap<>(), null, null);
        manager.addExpenses(ledger);
        state.syncExpenseList();
        return state;
    }

    private static Expense spend(double amount, String category, int month, int day) {
        return new Expense(amount, category, LocalDate.of(2026, month, day), "Corner Shop " + category);
    }

    /** From {@code from} to May: 1000 of groceries early and 1000 late in the month, and 500 of fuel. */
    private static List<Expense> steady(int from) {
        List<Expense> ledger = new ArrayList<>();
        for (int m = from; m <= 5; m++) {
            ledger.addAll(List.of(spend(1000, "Groceries", m, 2), spend(1000, "Groceries", m, 25), spend(500, "Fuel", m, 10)));
        }
        return ledger;
    }

    @Test
    void unfinishedMonthIsComparedWithTheSameDays() {
        List<Expense> ledger = steady(1);
        ledger.addAll(List.of(spend(1600, "Groceries", 6, 3), spend(510, "Fuel", 6, 18), spend(900, "Gifts", 6, 12)));
        UsualSpend u = UsualSpend.of(state(ledger), YearMonth.of(2026, 6), TODAY);
        assertEquals(600, u.change("Groceries"), 0.001, "against the 1000 usually spent by the 18th, not 2000");
        assertEquals(0, u.change("Fuel"), "ordinary ups and downs aren't mentioned");
        assertEquals(900, u.change("Gifts"), 0.001);
        assertTrue(u.isRare("Gifts"));
        assertEquals(3010 - 1500, u.totalChange(), 0.001);
    }

    @Test
    void finishedMonthUsesAllOfIt() {
        List<Expense> ledger = steady(1);
        ledger.add(spend(10, "Fuel", 6, 18));
        ledger.add(spend(3000, "Groceries", 5, 28));
        UsualSpend u = UsualSpend.of(state(ledger), YearMonth.of(2026, 5), TODAY);
        assertEquals(3000, u.change("Groceries"), 0.001);
    }

    @Test
    void oneOddMonthDoesNotChangeWhatIsUsual() {
        List<Expense> ledger = steady(1);
        ledger.add(spend(20000, "Fuel", 3, 11));
        ledger.add(spend(500, "Fuel", 6, 18));
        assertEquals(0, UsualSpend.of(state(ledger), YearMonth.of(2026, 6), TODAY).change("Fuel"));
    }

    @Test
    void saysNothingWithoutEnoughToGoOn() {
        List<Expense> twoMonths = steady(4);
        twoMonths.add(spend(5000, "Fuel", 6, 18));
        assertNull(UsualSpend.of(state(twoMonths), YearMonth.of(2026, 6), TODAY));

        List<Expense> earlyDays = steady(1);
        earlyDays.add(spend(5000, "Fuel", 6, 3));
        assertNull(UsualSpend.of(state(earlyDays), YearMonth.of(2026, 6), TODAY), "too early in the month");
        assertNull(UsualSpend.of(state(earlyDays), YearMonth.of(2026, 7), TODAY), "nothing there yet");
    }

    @Test
    void firstPartMonthIsLeftOut() {
        List<Expense> ledger = steady(3);
        ledger.add(spend(40, "Fuel", 2, 27)); // the first statement starts here
        ledger.add(spend(500, "Fuel", 6, 18));
        UsualSpend u = UsualSpend.of(state(ledger), YearMonth.of(2026, 6), TODAY);
        assertNotNull(u);
        assertEquals(500, u.usual().get("Fuel"), 0.001);
    }

    private static Expense imported(Expense e) {
        e.setImportId("imp");
        return e;
    }

    @Test
    void somethingTypedInDoesNotMakeAnUnfinishedStatementComplete() {
        List<Expense> ledger = steady(1);
        ledger.add(spend(1000, "Groceries", 6, 9));
        ledger.forEach(UsualSpendTest::imported);
        ledger.add(spend(40, "Coffee", 6, 19)); // by hand
        SharedState state = state(ledger);
        assertEquals(LocalDate.of(2026, 6, 9), UsualSpend.knownUntil(state, TODAY));
        assertEquals(0, UsualSpend.of(state, YearMonth.of(2026, 6), TODAY).totalChange(), 0.001, "1000 by the 9th is normal");
    }

    private static ImportRegistry.StatementRecord statement(String id, String bank, String account, LocalDate end) {
        return new ImportRegistry.StatementRecord(id, id, "f", bank, account, null, end, null, null, false, 1, TODAY.atStartOfDay());
    }

    /** Transactions of one import: 1000 on each of these days. */
    private static List<Expense> file(String id, double amount, LocalDate... days) {
        List<Expense> items = new ArrayList<>();
        for (LocalDate d : days) {
            Expense e = new Expense(amount, "Groceries", d, "Shop");
            e.setImportId(id);
            items.add(e);
        }
        return items;
    }

    private LocalDate knownUntil(List<List<Expense>> files, ImportRegistry.StatementRecord... statements) {
        ImportRegistry registry = new ImportRegistry(dir.resolve("p").toString());
        for (ImportRegistry.StatementRecord s : statements) registry.record(s, List.of());
        SharedState state = state(files.stream().flatMap(List::stream).toList());
        state.setImportRegistry(registry);
        return UsualSpend.knownUntil(state, LocalDate.of(2026, 7, 1));
    }

    @Test
    void theAccountInUseThatIsFurthestBehindDecides() {
        LocalDate may = LocalDate.of(2026, 5, 2);
        ImportRegistry.StatementRecord card = statement("card", "Bank", "card 11", LocalDate.of(2026, 6, 18)),
            main = statement("main", "Bank", "main 22", LocalDate.of(2026, 6, 10)), old = statement("old", "Bank", "old 33", LocalDate.of(2026, 1, 31));
        assertEquals(LocalDate.of(2026, 6, 10), knownUntil(List.of(file("card", 1000, may), file("main", 1000, may),
            file("old", 1000, LocalDate.of(2026, 1, 5))), card, main, old), "a closed account isn't waited for");
        assertEquals(LocalDate.of(2026, 6, 18), knownUntil(List.of(file("card", 1000, may), file("main", 5, may)), card, main),
            "nor is a savings account with a fee");
    }

    @Test
    void filesThatDoNotNameTheirAccountAreToldApartByTheirDays() {
        List<Expense> csv = file("csv", 1000, LocalDate.of(2026, 5, 1), LocalDate.of(2026, 5, 28));
        assertEquals(LocalDate.of(2026, 6, 30), knownUntil(List.of(csv, file("pdf", 1000, LocalDate.of(2026, 5, 29), LocalDate.of(2026, 6, 30))),
            statement("csv", "CSV", null, null), statement("pdf", "Bank", "main 22", LocalDate.of(2026, 6, 30))), "one account that carries on");
        assertEquals(LocalDate.of(2026, 6, 8), knownUntil(List.of(file("one", 1000, LocalDate.of(2026, 5, 1), LocalDate.of(2026, 6, 25)),
            file("two", 1000, LocalDate.of(2026, 5, 3), LocalDate.of(2026, 6, 8)))), "two accounts");
    }

    @Test
    void aBillPaidOnAnotherDayIsNotMoreSpending() {
        List<Expense> ledger = steady(1);
        for (int m = 1; m <= 4; m++) ledger.add(spend(8000, "Rent", m, 28));
        ledger.add(spend(8000, "Rent", 6, 1)); // May's
        ledger.addAll(List.of(spend(1000, "Groceries", 6, 3), spend(500, "Fuel", 6, 18)));
        UsualSpend u = UsualSpend.of(state(ledger), YearMonth.of(2026, 6), TODAY);
        assertFalse(u.isRare("Rent"));
        assertEquals(0, u.change("Rent"));
        assertEquals(0, u.totalChange(), 0.001);
    }

    @Test
    void theMainAccountDoesNotCarryOnAsASavingsAccount() {
        List<Expense> csv = file("csv", 1000, LocalDate.of(2026, 5, 1), LocalDate.of(2026, 5, 30)), pdf = file("pdf", 1000, LocalDate.of(2026, 6, 3), LocalDate.of(2026, 6, 30));
        assertEquals(LocalDate.of(2026, 6, 30), knownUntil(List.of(csv, pdf, file("fee", 3, LocalDate.of(2026, 6, 1))),
            statement("csv", "CSV", null, null), statement("pdf", "Bank", "main 22", LocalDate.of(2026, 6, 30)), statement("fee", "Bank", "savings 44", null)));
    }
}
