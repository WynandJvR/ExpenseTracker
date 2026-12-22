package com.wyn.expensetracker;

import org.junit.jupiter.api.Test;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** What the forms accept and suggest, without opening them. */
class FormInputTest {
    @Test
    void datesAreDayFirstAndUnambiguous() {
        LocalDate march5 = LocalDate.of(2026, 3, 5);
        FormDialog.DateText dates = new FormDialog.DateText();
        assertEquals("5 Mar 2026", dates.toString(march5));
        for (String typed : List.of("5 Mar 2026", "5 march 2026", "5/3/2026", "05-03-2026", "2026-03-05", "2026/3/5", " 5.3.2026 ", "5/3/26", "5 mar 26")) {
            assertEquals(march5, dates.fromString(typed), typed);
        }
        assertNull(dates.fromString(" "));
        assertNull(dates.problem());
        for (String wrong : List.of("soon", "31/2/2026", "12 Dec")) {
            assertThrows(DateTimeException.class, () -> dates.fromString(wrong), wrong);
            assertTrue(dates.problem().contains(wrong));
            assertNull(dates.problem(), "said once");
        }
    }

    @Test
    void budgetsAreSuggestedAboveTheAverage() {
        assertEquals(0, BudgetDialog.suggestedBudget(0), 1e-9);
        assertTrue(BudgetDialog.suggestedBudget(1240.5) >= 1240.5);
        assertTrue(BudgetDialog.suggestedBudget(1240.5) <= 1240.5 * 1.1);
    }

    @Test
    void everyFrequencyIsWorkedOutPerMonth() {
        assertEquals(1, RecurringController.perMonth(RecurrenceType.MONTHLY), 1e-9);
        assertEquals(1 / 12.0, RecurringController.perMonth(RecurrenceType.YEARLY), 1e-9);
        assertEquals(1 / 3.0, RecurringController.perMonth(RecurrenceType.QUARTERLY), 1e-9);
        assertEquals(52 / 12.0, RecurringController.perMonth(RecurrenceType.WEEKLY), 0.02);
    }

    @Test
    void tagsCantBreakTheSavedFile() {
        assertEquals("work trip", TagDialog.clean(" work, trip|\n"));
        assertEquals("", TagDialog.clean(null));
    }

    @Test
    void categoriesAreFoundWhileTyping() {
        List<String> all = List.of("Eating Out", "Groceries", "Pet Groceries", "Rent");
        assertEquals(all, CategoryPicker.matching(all, ""));
        assertEquals(List.of("Groceries", "Pet Groceries"), CategoryPicker.matching(all, "groc").subList(0, 2));
    }

    @Test
    void shortcutsReadLikeThePlatform() {
        assertEquals("⌘N", Shortcuts.command("N", true));
        assertEquals("Ctrl+N", Shortcuts.command("N", false));
    }

    @Test
    void interestIsNeverReadAsThousands() {
        assertEquals(11.125, DebtDialog.parsePercent("11,125"));
        assertEquals(11.125, DebtDialog.parsePercent("11.125"));
        assertEquals(0, DebtDialog.parsePercent(""));
        assertNull(DebtDialog.parsePercent("11125"));
    }

    @Test
    void changingACopyOfTheTagsLeavesTheTransactionAlone() {
        Expense e = new Expense(10, "Fuel", LocalDate.of(2026, 1, 1), "x");
        e.addTag("work");
        var before = e.getTags();
        e.setTags(List.of("a", "b").stream().collect(java.util.stream.Collectors.toSet()));
        e.setTags(before);
        assertEquals(java.util.Set.of("work"), e.getTags());
    }

    @Test
    void aTransferCountsAgainOnceItIsSomethingElse() {
        Expense paid = new Expense(500, "Groceries", LocalDate.of(2026, 1, 1), "SAVINGS");
        Expense transfer = TransactionActions.copy(paid, 500, TransactionClassifier.TRANSFERS, paid.getDate(), "SAVINGS");
        assertTrue(transfer.isExcluded());
        assertFalse(TransactionActions.copy(transfer, 500, "Groceries", paid.getDate(), "SAVINGS").isExcluded());
    }
}
