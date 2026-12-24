package com.wyn.expensetracker;

import javafx.collections.FXCollections;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Transfers stay out of the totals however they become transfers, and Undo undoes only what just happened. */
class TransactionActionsTest {
    @TempDir Path folder;
    private final ExpenseManager manager = new ExpenseManager();
    private SharedState state;
    private TransactionActions actions;

    @BeforeEach
    void open() {
        state = new SharedState(manager, new FileStorage(folder.toString()),
            FXCollections.observableArrayList("Food", "Gifts", "Transfers", "Uncategorized"), new HashMap<>(), null, null);
        actions = new TransactionActions(state);
    }

    private Expense row(double amount, String category, String description) {
        Expense e = new Expense(amount, category, LocalDate.of(2026, 12, 1), description);
        e.setExcluded("Transfers".equals(category));
        e.setImportId("imp");
        return e;
    }

    private void load(Expense... rows) { manager.loadExpenses(List.of(rows)); }

    @Test
    void aRuleThatFilesUnderTransfersAlsoStopsCountingIt() {
        load(row(2500, "Uncategorized", "Savings pocket"));
        state.getCategorizationRules().addRule("savings pocket", "Transfers");
        assertEquals(1, ImportController.recategorizeUncategorized(state));
        assertTrue(manager.getExpenses().get(0).isExcluded());
    }

    @Test
    void onlyUncategorisedPaymentsGetACategoryFromTheShopList() {
        load(row(90, "Uncategorized", "POS Purchase Car Wash Main Road"), row(80, "Gifts", "POS Purchase Car Wash Main Road"),
            row(70, "Uncategorized", "Card purchase"));
        Map<Expense, String> found = ImportController.categoriesForUncategorized(state);
        assertEquals(Set.of("Transport"), Set.copyOf(found.values()));
        assertSame(manager.getExpenses().get(0), found.keySet().iterator().next());
        assertEquals("Uncategorized", manager.getExpenses().get(0).getCategory(), "looking changes nothing");
    }

    @Test
    void mergingCategoriesKeepsTransfersInStepAndCanBeRolledBack() {
        load(row(4000, "Transfers", "A"), row(300, "Gifts", "B"));
        var before = manager.snapshotCategories();
        manager.renameCategory("Gifts", "Transfers");
        assertTrue(manager.getExpenses().stream().allMatch(Expense::isExcluded));
        manager.restoreCategories(before);
        assertEquals(1, manager.getExpenses().stream().filter(Expense::isExcluded).count());
        manager.renameCategory("Transfers", "Food");
        assertTrue(manager.getExpenses().stream().noneMatch(Expense::isExcluded));
    }

    @Test
    void similarTransfersFollowOutOfTransfersAndBackOnUndo() {
        load(row(100, "Transfers", "Payment To John Smith"), row(200, "Transfers", "Payment To John Smith"), row(300, "Transfers", "Payment To John Smith"));
        assertTrue(actions.setCategory(List.of(manager.getExpenses().get(0)), "Gifts").ok());
        assertTrue(manager.getExpenses().stream().allMatch(e -> "Gifts".equals(e.getCategory()) && !e.isExcluded()));
        manager.undo();
        assertTrue(manager.getExpenses().stream().allMatch(e -> "Transfers".equals(e.getCategory()) && e.isExcluded()));
    }

    @Test
    void changingNothingLeavesNothingToUndo() {
        load(row(100, "Food", "Checkers"), row(200, "Food", "Spar"));
        assertFalse(actions.setCategory(new ArrayList<>(manager.getExpenses()), "Food").changed());
        assertFalse(actions.changeTags(new ArrayList<>(manager.getExpenses()), Set.of(), Set.of("none")).changed());
        assertFalse(manager.canUndo());
    }

    @Test
    void undoingOneDecisionKeepsTheOthers() {
        assertTrue(actions.decide(List.of(), "first").ok());
        assertTrue(actions.decide(List.of(), "second").ok());
        manager.undo();
        assertEquals(Set.of("first"), Set.copyOf(state.getDismissedAnomalyKeys()));
    }
}
