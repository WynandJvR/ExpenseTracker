package com.wyn.expensetracker;

import javafx.collections.FXCollections;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Borrowed money isn't income and paying it back isn't spending, and undoing any of it leaves no trace. */
class LoansTest {
    private static final LocalDate DAY = LocalDate.of(2025, 3, 10);

    @TempDir Path folder;
    private final ExpenseManager manager = new ExpenseManager();
    private SharedState state;
    private Loans loans;
    private TransactionActions actions;

    @BeforeEach
    void open() {
        state = state(manager, folder);
        loans = new Loans(state);
        actions = new TransactionActions(state);
    }

    private static SharedState state(ExpenseManager manager, Path folder) {
        return new SharedState(manager, new FileStorage(folder.toString()),
            FXCollections.observableArrayList("Income", "Payments", "Transfers"), new HashMap<>(), null, null);
    }

    private static Expense in(double amount, int day, String description) {
        Expense e = out(amount, day, description);
        e.setCategory("Income");
        e.setIncome(true);
        return e;
    }

    private static Expense out(double amount, int day, String description) {
        Expense e = new Expense(amount, "Payments", DAY.plusDays(day), description);
        e.setImportId("imp");
        return e;
    }

    private void load(Expense... rows) {
        manager.loadExpenses(List.of(rows));
        state.syncExpenseList();
    }

    private Expense row(int i) { return manager.getExpenses().get(i); }

    private Expense find(String description) {
        return manager.getExpenses().stream().filter(e -> e.getDescription().equals(description)).findFirst().orElseThrow();
    }

    private double income() { return state.getExpenseList().stream().filter(SharedState::isIncomeItem).mapToDouble(Expense::getAmount).sum(); }

    private double spent() { return state.netSpend(state.getExpenseList()); }

    private double owed() {
        state.syncExpenseList();
        return state.debtStatus(state.getDebts().get(0)).balance;
    }

    private void borrow(Expense e, Debt into) {
        TransactionActions.Result r = loans.borrow(List.of(e), into);
        assertTrue(r.ok(), r.error());
        state.syncExpenseList();
    }

    private void payBack(Expense... rows) {
        TransactionActions.Result r = loans.payBack(List.of(rows), state.getDebts().get(0));
        assertTrue(r.ok(), r.error());
        state.syncExpenseList();
    }

    @Test
    void borrowingAndPayingBackStaysOutOfTheTotals() {
        load(in(5000, 0, "Salary"), in(3000, 1, "Magtape Credit Sam Loan"), out(700, 5, "FNB App Payment To Sam Rivers"), out(100, 6, "Bread"));
        assertEquals(8000, income(), 0.001);
        assertEquals(800, spent(), 0.001);

        borrow(row(1), null);
        assertEquals("Sam Loan", state.getDebts().get(0).getName());
        assertEquals(3000, owed(), 0.001);
        payBack(find("FNB App Payment To Sam Rivers"));
        assertEquals(2300, owed(), 0.001);
        assertEquals(5000, income(), 0.001);
        assertEquals(100, spent(), 0.001);

        manager.undo();
        manager.undo();
        state.syncExpenseList();
        assertTrue(state.getDebts().isEmpty());
        assertEquals(8000, income(), 0.001);
        assertEquals(800, spent(), 0.001);
        manager.redo();
        manager.redo();
        assertEquals(2300, owed(), 0.001);
    }

    @Test
    void moreFromTheSamePersonAddsToTheLoanAndACorrectedAmountFollows() {
        load(in(2000, 0, "Payshap Credit Sam Loan"), in(500, 9, "Magtape Credit Sam Loan"));
        borrow(row(0), null);
        borrow(find("Magtape Credit Sam Loan"), loans.sameLender(find("Magtape Credit Sam Loan")));
        assertEquals(1, state.getDebts().size());
        assertEquals(2500, owed(), 0.001);
        Expense second = find("Magtape Credit Sam Loan");
        assertTrue(actions.edit(second, TransactionActions.copy(second, 600, second.getCategory(), second.getDate(), second.getDescription())).ok());
        assertEquals(2600, owed(), 0.001);
    }

    @Test
    void aFinancedCarStillCountsAsSpending() {
        load(out(4000, 40, "Magtape Debit Wheelbank"));
        state.getDebts().add(new Debt("car", "Car", 12000, 0, 3, DAY, "MONTHLY", 4000, null));
        payBack(row(0));
        assertEquals(4000, spent(), 0.001, "the payments are all there is to see of the car");
        assertEquals(8000, owed(), 0.001);
    }

    @Test
    void sayingItCountsAfterAllTakesTheWholeLoanAway() {
        for (int way = 0; way < 4; way++) {
            state.getDebts().clear();
            load(in(3000, 1, "Sam Loan"), out(700, 5, "Sam Rivers"));
            borrow(row(0), null);
            payBack(find("Sam Rivers"));
            Expense money = find("Sam Loan");
            TransactionActions.Result r = switch (way) {
                case 0 -> loans.release(List.of(money));
                case 1 -> actions.setType(List.of(money), TransactionType.INCOME);
                case 2 -> loans.delete(state.getDebts().get(0));
                default -> actions.delete(List.of(money));
            };
            assertTrue(r.ok(), r.error());
            state.syncExpenseList();
            assertTrue(state.getDebts().isEmpty(), "way " + way);
            assertEquals(way == 3 ? 0 : 3000, income(), 0.001, "way " + way);
            assertEquals(700, spent(), 0.001, "way " + way);
            assertTrue(manager.getExpenses().stream().allMatch(e -> e.getDebtId() == null));
            manager.undo();
            assertEquals(2300, owed(), 0.001, "way " + way);
            assertEquals(0, income() + spent(), 0.001, "way " + way);
        }
    }

    @Test
    void importsRecogniseTheNextRepaymentOnlyWhenItsCertain() {
        load(in(3000, 1, "Sam Loan"), out(700, 5, "FNB App Payment To Sam Rivers"), out(90, 7, "FNB App Payment To Kim Stone"), out(80, 8, "FNB App Payment To Kim Stone"));
        borrow(row(0), null);
        payBack(find("FNB App Payment To Sam Rivers"), row(1).getDescription().contains("Kim") ? row(1) : manager.getExpenses().stream().filter(e -> e.getAmount() == 90).findFirst().orElseThrow());
        List<Expense> next = List.of(out(1000, 35, "FNB App Payment To Sam Rivers"), out(90, 36, "FNB App Payment To Kim Stone"), out(5000, 37, "FNB App Payment To Sam Rivers"), out(50, 38, "Bread"));
        assertEquals(1000, loans.recognise(next), 0.001);
        assertEquals(List.of(true, false, false, false), next.stream().map(e -> e.getDebtId() != null).toList(),
            "not a payee who gets other money too, and not more than is owed");
        assertTrue(next.get(0).isExcluded());
        manager.addExpenses(next);
        assertEquals(1210, owed(), 0.001);
    }

    @Test
    void asksAboutWhatLooksLikeALoanUntilItsAnswered() {
        load(in(3000, 1, "Rtc Credit Lening Vir Fiets"), in(9000, 2, "Salary"), out(400, 5, "FNB App Payment To Sam Lening"), out(60, 6, "Loaned Books Cafe"));
        assertEquals(1, Loans.suggestions(state).size(), "nothing to pay back yet, so only the money that came in");
        borrow(row(0), null);
        List<Loans.Suggestion> left = Loans.suggestions(state);
        assertEquals(List.of("FNB App Payment To Sam Lening"), left.stream().map(s -> s.transaction().getDescription()).toList());
        assertTrue(loans.dismiss(left.get(0).transaction()).ok());
        assertTrue(Loans.suggestions(state).isEmpty());
        manager.undo();
        assertEquals(1, Loans.suggestions(state).size());
    }

    @Test
    void anUndatedLoanIsNeverEstimatedAndKeepsItsKindOnDisk() throws Exception {
        load(in(3000, 1, "Sam, \"the\" Loan"), out(700, 5, "Sam Rivers"));
        borrow(row(0), null);
        payBack(find("Sam Rivers"));
        Debt typed = Debt.withoutTerm("t", "Gran", 900, DAY, null);
        state.getStorage().saveDebts(List.of(state.getDebts().get(0), typed, new Debt("c", "Car", 1000, 5, 12, DAY, "MONTHLY", 90, null)));

        SharedState again = state(new ExpenseManager(), folder);
        again.getManager().loadExpenses(again.getStorage().loadExpenses());
        again.syncExpenseList();
        again.loadProfileData();
        assertEquals(3, again.getDebts().size());
        assertEquals(List.of(false, false, true), again.getDebts().stream().map(Debt::hasTerm).toList());
        assertEquals(List.of(true, false, false), again.getDebts().stream().map(Debt::isFromTransactions).toList());
        assertEquals(2300, again.debtStatus(again.getDebts().get(0)).balance, 0.001);
        assertEquals(900, again.debtStatus(again.getDebts().get(1)).balance, 0.001);
        assertFalse(again.debtStatus(again.getDebts().get(1)).estimated);
    }

    /** Whatever the order: the totals are what the transactions add up to, the files hold what's on screen, and undo is exact. */
    @Test
    void randomChangesKeepTotalsFilesAndUndoRight() throws Exception {
        for (int seed = 0; seed < 25; seed++) {
            Path dir = Files.createDirectory(folder.resolve("s" + seed));
            Random r = new Random(seed);
            ExpenseManager m = new ExpenseManager();
            SharedState st = state(m, dir);
            Loans ln = new Loans(st);
            TransactionActions act = new TransactionActions(st);
            List<Expense> start = new ArrayList<>();
            String[] who = {"Sam Loan", "Kim Stone", "Bread", "Salary"};
            for (int i = 0; i < 30; i++) {
                Expense e = r.nextInt(3) == 0 ? in(100 + r.nextInt(900), i, who[r.nextInt(4)]) : out(1 + r.nextInt(300), i, who[r.nextInt(4)]);
                if (r.nextInt(8) == 0) { e.setIncome(false); e.setCategory("Transfers"); e.setExcluded(true); }
                start.add(e);
            }
            m.loadExpenses(start);
            st.syncExpenseList();
            st.saveExpenses();
            Deque<String> history = new ArrayDeque<>(List.of(snapshot(st)));
            for (int step = 0; step < 80; step++) {
                List<Expense> all = new ArrayList<>(m.getExpenses());
                Collections.shuffle(all, r);
                List<Expense> some = all.subList(0, Math.min(all.size(), 1 + r.nextInt(3)));
                Debt any = st.getDebts().isEmpty() ? null : st.getDebts().get(r.nextInt(st.getDebts().size()));
                Command before = m.lastCommand();
                TransactionActions.Result result = switch (r.nextInt(9)) {
                    case 0 -> ln.borrow(some.stream().filter(e -> Loans.cameIn(e) || e.isExcluded()).toList(), r.nextBoolean() ? any : null);
                    case 1, 2, 3 -> any == null ? null : ln.payBack(some, any);
                    case 4 -> ln.release(some);
                    case 5 -> act.setType(some, TransactionType.values()[r.nextInt(4)]);
                    case 6 -> act.setCategory(some, r.nextBoolean() ? "Payments" : "Transfers");
                    case 7 -> r.nextInt(4) > 0 ? null : any != null && r.nextBoolean() ? ln.delete(any) : act.delete(some.subList(0, 1));
                    default -> null;
                };
                st.syncExpenseList();
                if (result != null) {
                    assertTrue(result.ok(), result.error());
                    if (m.lastCommand() != before) history.push(snapshot(st));
                } else if (m.canUndo()) {
                    m.undo();
                    st.syncExpenseList();
                    history.pop();
                    assertEquals(history.peek(), snapshot(st), "undo, seed " + seed + " step " + step);
                    st.saveExpenses();
                }
                check(st, "seed " + seed + " step " + step);
            }
            SharedState disk = state(new ExpenseManager(), dir);
            disk.getManager().loadExpenses(disk.getStorage().loadExpenses());
            disk.syncExpenseList();
            disk.loadProfileData();
            assertEquals(snapshot(st), snapshot(disk), "files, seed " + seed);
            while (m.canUndo()) m.undo();
            st.syncExpenseList();
            assertEquals(history.peekLast(), snapshot(st), "undo everything, seed " + seed);
        }
    }

    private static void check(SharedState st, String when) {
        Set<String> ids = new HashSet<>();
        for (Debt d : st.getDebts()) assertTrue(ids.add(d.getId()), when);
        for (Expense e : st.getExpenseList()) {
            if (e.getDebtId() == null) continue;
            assertTrue(ids.contains(e.getDebtId()), when + ": part of a loan that isn't there");
            assertTrue(e.isExcluded(), when + ": counted, though the borrowed money is here");
        }
        for (Debt d : st.getDebts()) {
            double got = 0, paid = 0;
            for (Expense e : st.getExpenseList()) {
                if (d.getId().equals(e.getDebtId())) { if (Loans.cameIn(e)) got += e.getAmount(); else paid += e.getAmount(); }
            }
            assertTrue(got > 0, when + ": a loan without any money");
            assertEquals(got, d.getPrincipal(), 0.01, when);
            assertEquals(Math.max(0, got - paid), st.debtStatus(d).balance, 0.01, when);
        }
    }

    private static String snapshot(SharedState st) {
        List<String> rows = new ArrayList<>();
        for (Expense e : st.getExpenseList()) {
            rows.add(e.getAmount() + "|" + e.getDate() + "|" + e.getDescription() + "|" + e.getCategory() + "|" + TransactionType.of(e) + "|" + e.isIncome() + "|" + e.getDebtId());
        }
        Collections.sort(rows);
        List<String> debts = new ArrayList<>();
        for (Debt d : st.getDebts()) debts.add(d.getId() + "|" + d.getName() + "|" + d.getPrincipal() + "|" + d.getStartDate());
        Collections.sort(debts);
        return String.join("\n", rows) + "\n--\n" + String.join("\n", debts);
    }
}
