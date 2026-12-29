package com.wyn.expensetracker;

import java.io.File;
import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Everything the user can do to transactions: add, edit, recategorise, delete. Each action is one
 * undo step, is saved straight away, and is rolled back if saving fails.
 */
final class TransactionActions {

    /** Descriptions too generic to learn a rule from. */
    private static final Set<String> UNLEARNABLE =
        Set.of("card purchase", "bank charges", "bank transaction", "bank fee");

    private final SharedState state;

    TransactionActions(SharedState state) { this.state = state; }

    /**
     * What an action did. {@code error} is null when it worked; {@code alsoMoved} counts similar
     * transactions that followed a category change (-1 when nothing could be learned from it).
     */
    record Result(String error, int alsoMoved, boolean changed) {
        boolean ok() { return error == null; }
        Result moved(int similar) { return new Result(error, similar, changed); }
        static Result done() { return new Result(null, -1, true); }
        /** Everything was already that way, so there is nothing to undo. */
        static Result unchanged() { return new Result(null, -1, false); }
        static Result failed(String why) { return new Result(why, -1, false); }
    }

    // ------------------------------------------------------------ actions

    Result add(Expense expense) {
        return run(List.of(new AddExpenseCommand(state.getManager(), expense)), Set.of(expense.getCategory()));
    }

    /** Replaces {@code old} with {@code updated}, learning from the change if its category is different. */
    Result edit(Expense old, Expense updated) {
        List<Command> steps = new ArrayList<>();
        if (old.getDebtId() != null && updated.getDebtId() == null) steps.addAll(new Loans(state).withoutThese(List.of(old)));
        steps.add(new EditExpenseCommand(state.getManager(), old, updated));
        int moved = -1;
        if (!updated.getCategory().equals(old.getCategory())) {
            Learned learned = learn(updated, old.getCategory(), updated.getCategory(), identitySet(List.of(old)));
            if (learned != null) {
                steps.add(learned.command);
                moved = learned.similar.size();
            }
        }
        Result r = run(steps, Set.of(updated.getCategory()));
        return r.ok() ? r.moved(moved) : r;
    }

    /** Moves {@code rows} to a category, and similar transactions with them. */
    Result setCategory(List<Expense> rows, String category) {
        List<Command> steps = new ArrayList<>();
        Set<Expense> handled = identitySet(rows);
        Set<String> learnedKeywords = new HashSet<>();
        int moved = -1;
        for (Expense row : rows) {
            if (row.getRecurringId() != null || category.equals(row.getCategory())) continue;
            steps.add(new EditExpenseCommand(state.getManager(), row,
                copy(row, row.getAmount(), category, row.getDate(), row.getDescription())));
            String keyword = learnableKeyword(row);
            if (keyword == null || !learnedKeywords.add(keyword.toLowerCase(Locale.ROOT))) continue;
            Learned learned = learn(row, row.getCategory(), category, handled);
            if (learned == null) continue;
            steps.add(learned.command);
            handled.addAll(learned.similar);
            moved = Math.max(moved, 0) + learned.similar.size();
        }
        if (steps.isEmpty()) return Result.unchanged();
        Result r = run(steps, Set.of(category));
        return r.ok() ? r.moved(moved) : r;
    }

    Result setType(List<Expense> rows, TransactionType type) {
        List<Command> steps = new ArrayList<>();
        List<Expense> leavingLoans = new ArrayList<>();
        for (Expense row : rows) {
            if (row.getRecurringId() != null || TransactionType.of(row) == type) continue;
            Expense updated = copy(row, row.getAmount(), row.getCategory(), row.getDate(), row.getDescription());
            type.applyTo(updated);
            if (row.getDebtId() != null && updated.getDebtId() == null) leavingLoans.add(row);
            steps.add(new EditExpenseCommand(state.getManager(), row, updated));
        }
        steps.addAll(0, withoutLoans(leavingLoans, rows));
        return steps.isEmpty() ? Result.unchanged() : run(steps, Set.of());
    }

    /** What happens to the rest of a loan when these are no longer part of it, apart from {@code handled} ones. */
    private List<Command> withoutLoans(List<Expense> leaving, List<Expense> handled) {
        return leaving.isEmpty() ? List.of() : new Loans(state).withoutThese(leaving, handled);
    }

    /** Adds and removes tags, leaving the other tags of each transaction alone. */
    Result changeTags(List<Expense> rows, Set<String> add, Set<String> remove) { return changeTags(rows, add, remove, null); }

    /** @param also done and undone together with the tags, or null */
    Result changeTags(List<Expense> rows, Set<String> add, Set<String> remove, Command also) {
        List<Command> steps = new ArrayList<>();
        for (Expense row : rows) {
            Set<String> tags = row.getTags();
            tags.removeAll(remove);
            tags.addAll(add);
            if (row.getRecurringId() != null || tags.equals(row.getTags())) continue;
            Expense updated = copy(row, row.getAmount(), row.getCategory(), row.getDate(), row.getDescription());
            updated.setTags(tags);
            steps.add(new EditExpenseCommand(state.getManager(), row, updated));
        }
        if (also != null) steps.add(also);
        if (steps.isEmpty()) return Result.unchanged();
        Result r = run(steps, Set.of());
        if (r.ok() && !state.getTags().containsAll(add)) {
            Set<String> known = new LinkedHashSet<>(state.getTags());
            known.addAll(add);
            state.getTags().setAll(known);
            try {
                state.getStorage().saveTags(new ArrayList<>(known));
            } catch (IOException e) {
                System.err.println("Failed to save the tag list: " + e.getMessage()); // the transactions have their tags
            }
        }
        return r;
    }

    /** Remembers what the user decided about a note or payment, as one undoable step. */
    Result decide(Collection<String> forget, String decision) { return run(List.of(decision(forget, decision)), Set.of()); }

    /** Takes back some decisions and adds one (or none, when null). Undo touches only these. */
    Command decision(Collection<String> forget, String decision) {
        Set<String> removed = new HashSet<>(forget), added = decision == null ? Set.of() : Set.of(decision);
        removed.retainAll(state.getDismissedAnomalyKeys());
        return new Command() {
            @Override public void execute() {
                String problem = replace(removed, added);
                if (problem != null) throw new IllegalArgumentException(problem);
            }
            @Override public void undo() {
                String problem = replace(added, removed);
                if (problem != null) System.err.println(problem);
            }
        };
    }

    private String replace(Set<String> remove, Set<String> add) {
        Set<String> decisions = new HashSet<>(state.getDismissedAnomalyKeys());
        decisions.removeAll(remove);
        decisions.addAll(add);
        try {
            state.getStorage().saveDismissedAnomalies(decisions);
        } catch (IOException e) {
            return "Couldn't save: " + e.getMessage();
        }
        state.getDismissedAnomalyKeys().clear();
        state.getDismissedAnomalyKeys().addAll(decisions);
        return null;
    }

    /** Deletes transactions; a generated recurring occurrence is skipped on that date instead. */
    Result delete(List<Expense> rows) {
        List<Command> steps = new ArrayList<>();
        steps.addAll(withoutLoans(rows, rows));
        for (Expense row : rows) steps.add(new DeleteExpenseCommand(state.getManager(), row));
        Result r = run(steps, Set.of());
        if (r.ok()) {
            for (Expense row : rows) if (hasOwnReceipt(row)) receiptFile(row).delete();
        }
        return r;
    }

    /**
     * The user says this payee is one of their own accounts (a savings account, their credit card):
     * every matching transaction becomes a transfer, and future imports are treated the same way.
     * Returns how many transactions changed, or an error.
     */
    Result markAsOwnAccount(Expense item) {
        String keyword = learnableKeyword(item);
        if (keyword == null) return Result.failed("That description is too general to recognise an account by.");
        CategorizationRules rule = new CategorizationRules();
        rule.addRule(keyword, TransactionClassifier.TRANSFERS);
        List<Expense> matches = new ArrayList<>();
        for (Expense e : state.getManager().getExpenses()) {
            if (e.getRecurringId() != null || e.isExcluded()) continue;
            if (e == item || TransactionClassifier.TRANSFERS.equals(rule.categorize(e.getDescription()))) matches.add(e);
        }
        Result r = run(List.of(new LearnRuleCommand(keyword, TransactionClassifier.TRANSFERS, matches)),
            Set.of(TransactionClassifier.TRANSFERS));
        return r.ok() ? r.moved(matches.size()) : r;
    }

    /**
     * Shows {@code name} instead of the bank's text for everything with this shop or person, now and
     * in future imports. A blank name brings the bank's text back.
     */
    Result rename(Expense item, String name) {
        String key = PayeeNames.key(item.getDescription());
        if (key.isEmpty()) return Result.failed("The bank's description doesn't say who this was, so it can't be renamed everywhere.");
        String wanted = name == null ? "" : name.trim(), was = state.getPayeeNames().all().getOrDefault(key, "");
        if (wanted.length() > PayeeNames.MAX_LENGTH) return Result.failed("Use a name of up to " + PayeeNames.MAX_LENGTH + " characters.");
        if (wanted.equals(was)) return Result.unchanged();
        return run(List.of(nameCommand(key, wanted, was)), Set.of());
    }

    private Command nameCommand(String key, String name, String was) {
        return new Command() {
            @Override public void execute() {
                try {
                    saveName(key, name);
                } catch (IOException e) {
                    throw new IllegalArgumentException("Couldn't save: " + e.getMessage());
                }
            }
            @Override public void undo() {
                try {
                    saveName(key, was);
                } catch (IOException e) {
                    System.err.println("Failed to save names: " + e.getMessage());
                }
            }
        };
    }

    /** Saved before it's used, so a failed save changes nothing. */
    private void saveName(String key, String name) throws IOException {
        PayeeNames changed = new PayeeNames();
        changed.loadFrom(state.getPayeeNames().all());
        changed.set(key, name);
        state.getStorage().savePayeeNames(changed.all());
        state.getPayeeNames().set(key, name);
    }

    /**
     * Attaches emailed receipts to their payments. A receipt also says what the bank didn't: the shop
     * when the payment has no name or a cut-off one, and from that often the category.
     */
    Result attachReceipts(List<ReceiptMatcher.Match> matches) {
        List<Command> steps = new ArrayList<>();
        Set<String> categories = new HashSet<>(), named = new HashSet<>();
        for (ReceiptMatcher.Match m : matches) {
            Expense old = m.payment();
            // The ledger may have changed while the list was open.
            if (hasOwnReceipt(old) || state.getManager().getExpenses().stream().noneMatch(e -> e == old)) continue;
            String description = old.getDescription() == null ? "" : old.getDescription().trim();
            if (description.isEmpty() || UnusualFinder.NAMELESS.matcher(description).matches()) description = (description + " " + m.shop()).trim();
            String category = old.getCategory();
            if (TransactionClassifier.UNCATEGORIZED.equals(category)) {
                String likely = suggestCategory(m.shop(), state.getCategorizationRules(), state.getManager().getExpenses());
                if (likely != null && !TransactionClassifier.TRANSFERS.equals(likely) && !"Income".equals(likely)) category = likely;
            }
            Expense updated = copy(old, old.getAmount(), category, old.getDate(), description);
            categories.add(category);
            steps.add(new EditExpenseCommand(state.getManager(), old, updated));
            steps.add(new AttachCommand(old, updated, m));
            String key = PayeeNames.key(description);
            if (isCutOff(key, m.shop()) && state.getPayeeNames().nameFor(description) == null && named.add(key)) steps.add(nameCommand(key, m.shop(), ""));
        }
        if (steps.isEmpty()) return Result.unchanged();
        // Saved once at the end, whether that's of doing or of undoing them.
        steps.add(0, saveEmails(false));
        steps.add(saveEmails(true));
        Result r = run(steps, categories);
        if (!r.ok() && state.getImportRegistry() != null) { // it's the disk that failed: the user didn't turn anything down
            matches.forEach(m -> state.getImportRegistry().receiptForgotten(m.id()));
            saveEmails(true).execute();
        }
        return r;
    }

    /** Saves which emails are in use after everything is done ({@code atEnd}) or undone. */
    private Command saveEmails(boolean atEnd) {
        return new Command() {
            @Override public void execute() { if (atEnd) save(); }
            @Override public void undo() { if (!atEnd) save(); }

            private void save() {
                if (state.getImportRegistry() == null) return;
                try {
                    state.getImportRegistry().save();
                } catch (IOException e) {
                    System.err.println("Failed to save which emails were used: " + e.getMessage());
                }
            }
        };
    }

    /**
     * Whether the bank's name for a shop stops in the middle of a word of its real one ("blue door c" for
     * "Blue Door Coffee"). "Uber" isn't cut off from "Uber Eats": those are two different things.
     */
    static boolean isCutOff(String key, String shop) {
        String bank = key.replaceAll("[^\\p{L}\\p{N}]+", ""), full = shop.toLowerCase(Locale.ROOT);
        if (bank.length() < 4) return false;
        int at = 0;
        for (int i = 0; i < full.length(); i++) {
            if (!Character.isLetterOrDigit(full.charAt(i))) continue;
            if (at == bank.length()) return Character.isLetterOrDigit(full.charAt(i - 1));
            if (full.charAt(i) != bank.charAt(at++)) return false;
        }
        return false;
    }

    /** Keeps the receipt's file next to the data for as long as it's attached. */
    private final class AttachCommand implements Command {
        private final Expense before, payment;
        private final ReceiptMatcher.Match match;
        private final String fileName;

        AttachCommand(Expense before, Expense payment, ReceiptMatcher.Match match) {
            this.before = before;
            this.payment = payment;
            this.match = match;
            this.fileName = "email_" + match.emailed() + "_" + java.util.UUID.randomUUID().toString().substring(0, 8) + match.extension();
        }

        @Override public void execute() {
            if (hasOwnReceipt(before)) { // the user added one themselves between Undo and Redo
                payment.setReceiptPath(before.getReceiptPath());
                return;
            }
            try {
                java.nio.file.Files.write(file(), match.file());
            } catch (IOException e) {
                throw new IllegalArgumentException("Couldn't save a receipt: " + e.getMessage());
            }
            payment.setReceiptPath(fileName);
            if (state.getImportRegistry() != null) state.getImportRegistry().receiptAttached(match.id(), fileName);
        }

        @Override public void undo() {
            if (fileName.equals(payment.getReceiptPath())) payment.setReceiptPath(null); // not one attached since
            file().toFile().delete();
            if (state.getImportRegistry() != null) state.getImportRegistry().receiptDeclined(match.id());
        }

        private java.nio.file.Path file() { return java.nio.file.Path.of(state.getStorage().getReceiptsDir(), fileName); }
    }

    // ------------------------------------------------------------ suggestions

    /**
     * The category a description most likely belongs to: the user's own rules first, then what they
     * called the same thing last time, then the built-in merchant list. Null when there's no good guess.
     */
    static String suggestCategory(String description, CategorizationRules rules, Collection<Expense> ledger) {
        if (description == null || description.trim().length() < 3) return null;
        String wanted = description.trim();
        String byRule = rules == null ? null : rules.categorize(wanted);
        if (byRule != null) return byRule;
        Expense latest = null;
        for (Expense e : ledger) {
            if (e.getDescription() == null || !e.getDescription().trim().equalsIgnoreCase(wanted)) continue;
            if (TransactionClassifier.UNCATEGORIZED.equals(e.getCategory())) continue;
            if (latest == null || e.getDate().isAfter(latest.getDate())) latest = e;
        }
        return latest != null ? latest.getCategory() : TransactionClassifier.builtInCategory(wanted);
    }

    // ------------------------------------------------------------ helpers

    /** Copy of {@code old} with the four main fields replaced and everything else carried over. */
    static Expense copy(Expense old, double amount, String category, LocalDate date, String description) {
        Expense updated = new Expense(amount, old.getCategory(), date, description);
        updated.setImportId(old.getImportId());
        updated.setExcluded(old.isExcluded());
        updated.setIncome(old.isIncome());
        updated.setRefund(old.isRefund());
        updated.setTags(old.getTags());
        updated.setCurrency(old.getCurrency());
        updated.setReceiptPath(old.getReceiptPath());
        updated.setDebtId(old.getDebtId());
        TransactionType.recategorize(updated, category);
        return updated;
    }

    /** The keyword a rule would be learned from, or null for generic descriptions. */
    static String learnableKeyword(Expense e) { return learnableKeyword(e.getDescription()); }

    static String learnableKeyword(String description) {
        String keyword = CategorizationRules.keywordFor(description);
        return keyword == null || UNLEARNABLE.contains(keyword.toLowerCase(Locale.ROOT)) ? null : keyword;
    }

    /** A receipt that belongs to this row alone (an occurrence may share its series' file). */
    static boolean hasOwnReceipt(Expense e) {
        return e.getRecurringId() == null && e.getReceiptPath() != null && !e.getReceiptPath().isEmpty();
    }

    File receiptFile(Expense e) {
        File file = new File(e.getReceiptPath());
        return file.isAbsolute() ? file : new File(state.getStorage().getReceiptsDir(), e.getReceiptPath());
    }

    private record Learned(LearnRuleCommand command, List<Expense> similar) {}

    /**
     * What a category change teaches: a rule for this merchant, plus the similar transactions that
     * should follow. Null when the description is too generic.
     */
    private Learned learn(Expense edited, String oldCategory, String category, Set<Expense> skip) {
        String keyword = learnableKeyword(edited);
        if (edited.getRecurringId() != null || keyword == null) return null;
        CategorizationRules rule = new CategorizationRules(); // just this rule, to find what it would match
        rule.addRule(keyword, category);
        // Moving to Transfers says "this is my own account": money both in and out, whatever category
        // it had. Other categories only move same-direction rows on the old category or uncategorised.
        boolean ownAccount = TransactionClassifier.TRANSFERS.equals(category);
        boolean wasOwnAccount = TransactionClassifier.TRANSFERS.equals(oldCategory);
        List<Expense> similar = new ArrayList<>();
        for (Expense e : state.getManager().getExpenses()) {
            if (skip.contains(e) || e.getRecurringId() != null) continue;
            // Rows the user left out themselves stay put; transfers follow when this account isn't theirs after all.
            if (e.isExcluded() && !(wasOwnAccount && oldCategory.equals(e.getCategory()))) continue;
            if (!ownAccount) {
                if (e.isIncome() != edited.isIncome()) continue;
                if (!oldCategory.equals(e.getCategory())
                    && !TransactionClassifier.UNCATEGORIZED.equals(e.getCategory())) continue;
            }
            if (category.equals(rule.categorize(e.getDescription()))) similar.add(e);
        }
        return new Learned(new LearnRuleCommand(keyword, category, similar), similar);
    }

    /** Runs the steps as one undoable change and saves it. Refreshes the screen when it worked. */
    Result run(List<Command> steps, Set<String> categoriesUsed) {
        ExpenseManager manager = state.getManager();
        try {
            manager.executeCommand(steps.size() == 1 ? steps.get(0) : new CompositeCommand(steps));
        } catch (IllegalArgumentException e) {
            return Result.failed(e.getMessage());
        }
        List<String> added = new ArrayList<>();
        for (String c : categoriesUsed) {
            if (!state.getCategories().contains(c)) added.add(c);
        }
        state.getCategories().addAll(added);
        try {
            state.saveExpenses();
            state.saveRecurringOverrides(); // a deleted occurrence is stored as a skipped date
            if (!added.isEmpty()) state.getStorage().saveCategories(state.getCategories());
        } catch (IOException e) {
            manager.rollbackLastCommand();
            state.getCategories().removeAll(added);
            state.requestRefresh();
            return Result.failed("Couldn't save: " + e.getMessage());
        }
        state.requestRefresh();
        return Result.done();
    }

    private static Set<Expense> identitySet(Collection<Expense> rows) {
        Set<Expense> set = Collections.newSetFromMap(new IdentityHashMap<>());
        set.addAll(rows);
        return set;
    }

    /** Adds the rule keyword → category (replacing an older one for that keyword) and moves {@code rows} to it. */
    private final class LearnRuleCommand implements Command {
        private final String keyword;
        private final String category;
        private final List<Expense> rows;
        private final Map<String, String> replacedRules = new LinkedHashMap<>();
        private final Map<Expense, Expense> before = new IdentityHashMap<>();

        LearnRuleCommand(String keyword, String category, List<Expense> rows) {
            this.keyword = keyword;
            this.category = category;
            this.rows = List.copyOf(rows);
        }

        @Override
        public void execute() {
            CategorizationRules rules = state.getCategorizationRules();
            replacedRules.clear();
            for (Map.Entry<String, String> r : new HashMap<>(rules.getRules()).entrySet()) {
                if (r.getKey().equalsIgnoreCase(keyword)) replacedRules.put(r.getKey(), r.getValue());
            }
            rules.addRule(keyword, category);
            for (Expense e : rows) {
                before.put(e, copy(e, e.getAmount(), e.getCategory(), e.getDate(), e.getDescription()));
                TransactionType.recategorize(e, category);
            }
            saveRules();
        }

        @Override
        public void undo() {
            CategorizationRules rules = state.getCategorizationRules();
            rules.removeRule(keyword);
            replacedRules.forEach(rules::addRule);
            for (Expense e : rows) {
                Expense was = before.get(e);
                e.setCategory(was.getCategory());
                e.setExcluded(was.isExcluded());
                e.setIncome(was.isIncome());
                e.setRefund(was.isRefund());
            }
            saveRules();
        }

        private void saveRules() {
            state.invalidateSpendCache();
            try {
                state.getStorage().saveCategorizationRules(state.getCategorizationRules().getRules());
            } catch (IOException e) {
                System.err.println("Failed to save rules: " + e.getMessage());
            }
        }
    }
}
