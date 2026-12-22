package com.wyn.expensetracker;

import javafx.collections.FXCollections;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Thousands of random edits, undos and redos. Whatever the order, the files must hold exactly
 * what's in memory, and undoing everything must bring back exactly what was there before.
 */
class RandomActionsTest {
    private static final List<String> CATEGORIES = List.of("Groceries", "Fuel", "Home", TransactionClassifier.TRANSFERS, TransactionClassifier.UNCATEGORIZED);
    private static final List<String> PLACES = List.of("Checkers Somerville", "Engen N2", "John Savings", "Netflix.com", "Dr \"Bones\", Smith", "Café Olé");

    @TempDir Path dir;

    private static List<String> lines(Collection<Expense> ledger) {
        return ledger.stream().filter(e -> e.getRecurringId() == null).map(e -> String.join("|", String.valueOf(e.getAmount()),
            e.getCategory(), e.getDate().toString(), e.getDescription(), "" + e.isIncome(), "" + e.isRefund(), "" + e.isExcluded(),
            new TreeSet<>(e.getTags()).toString(), String.valueOf(e.getCurrency()), String.valueOf(e.getImportId()))).sorted().toList();
    }

    @Test
    void filesAndMemoryAgreeAndUndoIsExact() throws Exception {
        for (int seed = 0; seed < 12; seed++) {
            Path folder = Files.createDirectory(dir.resolve("p" + seed));
            Random r = new Random(seed);
            FileStorage storage = new FileStorage(folder.toString());
            ExpenseManager manager = new ExpenseManager();
            List<Expense> start = new ArrayList<>();
            for (int i = 0; i < 60; i++) {
                Expense e = new Expense(1 + r.nextInt(90000) / 100.0, CATEGORIES.get(r.nextInt(5)), LocalDate.of(2026, 1 + r.nextInt(12), 1 + r.nextInt(28)), PLACES.get(r.nextInt(6)));
                if (r.nextInt(6) == 0) e.setIncome(true); else if (r.nextInt(8) == 0) e.setRefund(true);
                e.setExcluded(TransactionClassifier.TRANSFERS.equals(e.getCategory()));
                if (r.nextInt(4) == 0) e.addTag("work");
                if (r.nextInt(3) == 0) e.setImportId("IMP-1");
                start.add(e);
            }
            manager.loadExpenses(start);
            SharedState state = new SharedState(manager, storage, FXCollections.observableArrayList(CATEGORIES), new HashMap<>(), null, null);
            state.saveExpenses();
            TransactionActions actions = new TransactionActions(state);
            List<String> original = lines(manager.getExpenses());
            Map<String, String> originalRules = Map.copyOf(state.getCategorizationRules().getRules());
            Deque<List<String>> history = new ArrayDeque<>();
            history.push(original);

            for (int step = 0; step < 150; step++) {
                List<Expense> all = manager.getExpenses().stream().filter(e -> e.getRecurringId() == null).toList();
                List<Expense> some = new ArrayList<>(all);
                Collections.shuffle(some, r);
                some = new ArrayList<>(some.subList(0, Math.min(some.size(), 1 + r.nextInt(4))));
                Command before = manager.lastCommand();
                int what = some.isEmpty() ? 0 : r.nextInt(9);
                TransactionActions.Result result = switch (what) {
                    case 0 -> actions.add(new Expense(1 + r.nextInt(5000), CATEGORIES.get(r.nextInt(5)), LocalDate.of(2026, 5, 1 + r.nextInt(28)), PLACES.get(r.nextInt(6))));
                    case 1 -> actions.edit(some.get(0), TransactionActions.copy(some.get(0), 1 + r.nextInt(900), CATEGORIES.get(r.nextInt(5)), LocalDate.of(2026, 7, 3), PLACES.get(r.nextInt(6))));
                    case 2, 3 -> actions.setCategory(some, CATEGORIES.get(r.nextInt(5)));
                    case 4 -> actions.setType(some, TransactionType.values()[r.nextInt(4)]);
                    case 5 -> actions.changeTags(some, Set.of("trip" + r.nextInt(3)), Set.of("work"));
                    case 6 -> r.nextInt(3) == 0 ? actions.delete(some) : actions.markAsOwnAccount(some.get(0));
                    default -> null; // undo or redo below
                };
                if (result == null) {
                    if (what == 7 && manager.canUndo()) {
                        manager.undo();
                        history.pop();
                        assertEquals(history.peek(), lines(manager.getExpenses()), "undo, seed " + seed + " step " + step);
                        if (r.nextBoolean()) {
                            manager.redo();
                            history.push(lines(manager.getExpenses()));
                        }
                        state.saveExpenses();
                    }
                } else {
                    assertTrue(result.ok(), result.error());
                    if (manager.lastCommand() != before) history.push(lines(manager.getExpenses()));
                }
                if (step % 10 == 0) {
                    assertEquals(lines(manager.getExpenses()), lines(new FileStorage(folder.toString()).loadExpenses()), "files, seed " + seed + " step " + step);
                }
            }
            while (manager.canUndo()) manager.undo();
            assertEquals(original, lines(manager.getExpenses()), "undo everything, seed " + seed);
            assertEquals(originalRules, Map.copyOf(state.getCategorizationRules().getRules()), "rules, seed " + seed);
        }
    }
}
