package com.wyn.expensetracker;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Loans recognised on the transactions themselves: money that came in is marked as borrowed, and payments
 * as paying it back. Borrowed money isn't income and giving it back isn't spending, so both stay out of the
 * totals. When the borrowed money never came into this account (a financed car), the payments are the only
 * trace of what it cost, so those do count.
 */
final class Loans {
    private static final Pattern WORDS = Pattern.compile("(?<!\\p{L})(loans?|lening|geleen|borrow(ed)?)(?!\\p{L})",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final double CENT = 0.005;

    private final SharedState state;
    private final TransactionActions actions;

    Loans(SharedState state) {
        this.state = state;
        this.actions = new TransactionActions(state);
    }

    // ------------------------------------------------------------ what there is

    static boolean cameIn(Expense e) { return e.isIncome() || e.isRefund(); }

    static Debt byId(SharedState state, String id) {
        return id == null ? null : state.getDebts().stream().filter(d -> d.getId().equals(id)).findFirst().orElse(null);
    }

    /** Loans that money can be added to: those made from transactions. */
    List<Debt> borrowed() { return state.getDebts().stream().filter(Debt::isFromTransactions).toList(); }

    /** Loans that still have something to pay back. */
    List<Debt> owing() { return state.getDebts().stream().filter(d -> state.debtStatus(d).balance > CENT).toList(); }

    private List<Expense> linkedTo(String debtId) {
        return state.getManager().getExpenses().stream().filter(e -> e.getRecurringId() == null && debtId.equals(e.getDebtId())).toList();
    }

    /** Whether the money of this loan is among the transactions. */
    private boolean received(String debtId) { return linkedTo(debtId).stream().anyMatch(Loans::cameIn); }

    // ------------------------------------------------------------ questions for the user

    /** A transaction that looks like part of a loan. {@code loans} are the ones it may pay back; empty for borrowed money. */
    record Suggestion(Expense transaction, List<Debt> loans) {
        boolean borrowed() { return loans.isEmpty(); }
    }

    /** Counted transactions whose description speaks of a loan, newest first, without those the user said no to. */
    static List<Suggestion> suggestions(SharedState state) {
        List<Debt> owing = null;
        List<Suggestion> found = new ArrayList<>();
        for (Expense e : state.getManager().getExpenses()) {
            if (e.getRecurringId() != null || e.isExcluded() || e.isRefund() || e.getDebtId() != null) continue;
            if (e.getDescription() == null || !WORDS.matcher(e.getDescription()).find()) continue;
            if (state.getDismissedAnomalyKeys().contains(notALoanKey(e))) continue;
            if (e.isIncome()) {
                found.add(new Suggestion(e, List.of()));
                continue;
            }
            if (owing == null) owing = new Loans(state).owing();
            List<Debt> since = owing.stream().filter(d -> !e.getDate().isBefore(d.getStartDate())).toList();
            // One that a loan already recognises by its text is counted there.
            if (!since.isEmpty() && since.stream().noneMatch(d -> e.getImportId() != null && d.matchesPaymentKeyword(e.getDescription()))) {
                found.add(new Suggestion(e, since));
            }
        }
        found.sort(Comparator.comparing((Suggestion s) -> s.transaction().getDate()).reversed());
        return found;
    }

    private static String notALoanKey(Expense e) { return "not-a-loan|" + e.getDate() + "|" + e.getAmount() + "|" + e.getDescription(); }

    TransactionActions.Result dismiss(Expense e) { return actions.decide(List.of(), notALoanKey(e)); }

    /** Other payments to whoever {@code payment} went to since the loan began, which are probably repayments too. */
    List<Expense> alike(Expense payment, Debt loan) {
        return counted(state.getManager().getExpenses(), PayeeNames.key(payment.getDescription()), loan).stream().filter(e -> e != payment).toList();
    }

    private static List<Expense> counted(Collection<Expense> ledger, String payee, Debt loan) {
        if (payee.isEmpty()) return List.of();
        return ledger.stream().filter(e -> e.getRecurringId() == null && !cameIn(e) && !e.isExcluded() && e.getDebtId() == null
            && !e.getDate().isBefore(loan.getStartDate()) && payee.equals(PayeeNames.key(e.getDescription()))).toList();
    }

    // ------------------------------------------------------------ actions

    /** Marks money that came in as borrowed: more of {@code loan}, or a new one when that's null. */
    TransactionActions.Result borrow(List<Expense> rows, Debt loan) {
        List<Command> steps = new ArrayList<>();
        List<Expense> open = rows.stream().filter(e -> e.getRecurringId() == null && e.getDebtId() == null).toList();
        if (open.isEmpty()) return TransactionActions.Result.unchanged();
        Debt into = loan;
        if (into == null) {
            Expense first = Collections.min(open, Comparator.comparing(Expense::getDate));
            CurrencyManager cm = state.getCurrencyManager();
            String currency = cm.resolveExpenseCurrency(first);
            double total = open.stream().mapToDouble(e -> cm.toBase(e.getAmount(), e.getCurrency())).sum() / (cm.getRate(currency) > 0 ? cm.getRate(currency) : 1);
            into = Debt.withoutTerm(java.util.UUID.randomUUID().toString().substring(0, 8), state.title(first), total, first.getDate(), currency);
            into.setFromTransactions(true);
            steps.add(new DebtCommand(into, true));
        }
        for (Expense e : open) {
            Expense updated = linked(e, into.getId(), true);
            if (!cameIn(updated)) updated.setIncome(true); // the bank only said it was a transfer
            steps.add(new EditExpenseCommand(state.getManager(), e, updated));
        }
        return actions.run(steps, Set.of());
    }

    /** The loan that money from this sender was put in before, so that saying yes twice doesn't make two of them; or null. */
    Debt sameLender(Expense e) {
        String name = state.title(e);
        return borrowed().stream().filter(d -> d.getName().equalsIgnoreCase(name)).findFirst().orElse(null);
    }

    /** Marks payments as paying back {@code loan}. */
    TransactionActions.Result payBack(List<Expense> rows, Debt loan) {
        boolean received = received(loan.getId());
        List<Command> steps = new ArrayList<>();
        for (Expense e : rows) {
            if (e.getRecurringId() != null || e.getDebtId() != null || cameIn(e)) continue;
            steps.add(new EditExpenseCommand(state.getManager(), e, linked(e, loan.getId(), e.isExcluded() || received)));
        }
        return steps.isEmpty() ? TransactionActions.Result.unchanged() : actions.run(steps, Set.of());
    }

    /** These have nothing to do with a loan after all. */
    TransactionActions.Result release(List<Expense> rows) {
        List<Expense> linked = rows.stream().filter(e -> e.getDebtId() != null).toList();
        if (linked.isEmpty()) return TransactionActions.Result.unchanged();
        List<Command> steps = new ArrayList<>(withoutThese(linked));
        for (Expense e : linked) steps.add(new EditExpenseCommand(state.getManager(), e, linked(e, null, isTransfer(e))));
        return actions.run(steps, Set.of());
    }

    /** Deletes a loan. What was marked as part of it counts as income and spending again. */
    TransactionActions.Result delete(Debt loan) {
        List<Command> steps = new ArrayList<>();
        steps.add(new DebtCommand(loan, false));
        for (Expense e : linkedTo(loan.getId())) steps.add(new EditExpenseCommand(state.getManager(), e, linked(e, null, isTransfer(e))));
        return actions.run(steps, Set.of());
    }

    /** Loans that would be gone without these transactions, because they are all of the money that was borrowed. */
    List<Debt> endedWithout(Collection<Expense> leaving) {
        Set<Expense> gone = identity(leaving);
        Set<String> ids = new LinkedHashSet<>();
        for (Expense e : leaving) if (e.getDebtId() != null && cameIn(e)) ids.add(e.getDebtId());
        return ids.stream().filter(id -> linkedTo(id).stream().noneMatch(e -> cameIn(e) && !gone.contains(e)))
            .map(id -> byId(state, id)).filter(Objects::nonNull).toList();
    }

    /** What else changes when these transactions stop being part of a loan. The transactions themselves are up to the caller. */
    List<Command> withoutThese(Collection<Expense> leaving) { return withoutThese(leaving, leaving); }

    /** @param handled transactions the caller changes itself, in the same step */
    List<Command> withoutThese(Collection<Expense> leaving, Collection<Expense> handled) {
        Set<Expense> gone = identity(handled);
        List<Command> steps = new ArrayList<>();
        for (Debt loan : endedWithout(leaving)) {
            boolean over = loan.isFromTransactions();
            if (over) steps.add(new DebtCommand(loan, false));
            // Without the borrowed money in the totals' sight, paying it back is spending again.
            for (Expense e : linkedTo(loan.getId())) {
                if (!gone.contains(e)) steps.add(new EditExpenseCommand(state.getManager(), e, linked(e, over ? null : loan.getId(), isTransfer(e))));
            }
        }
        return steps;
    }

    private static boolean isTransfer(Expense e) { return TransactionClassifier.TRANSFERS.equals(e.getCategory()); }

    private static Expense linked(Expense e, String debtId, boolean excluded) {
        Expense updated = TransactionActions.copy(e, e.getAmount(), e.getCategory(), e.getDate(), e.getDescription());
        updated.setDebtId(debtId);
        updated.setExcluded(excluded);
        return updated;
    }

    private static Set<Expense> identity(Collection<Expense> rows) {
        Set<Expense> set = Collections.newSetFromMap(new IdentityHashMap<>());
        set.addAll(rows);
        return set;
    }

    // ------------------------------------------------------------ importing

    /**
     * Marks new transactions that go where every payment since the loan began was a repayment. Anything less
     * certain is left alone: another loan paid at the same place, a payee who gets other money too, or more
     * than is still owed.
     * @return how much of the spending in {@code imported} turned out to be repayments, in the base currency
     */
    double recognise(List<Expense> imported) {
        double total = 0;
        List<Debt> owing = owing();
        if (owing.isEmpty()) return 0;
        List<Expense> ledger = state.getManager().getExpenses();
        List<Expense> byDate = new ArrayList<>(imported);
        byDate.sort(Comparator.comparing(Expense::getDate));
        java.util.Map<Debt, Double> left = new IdentityHashMap<>();
        for (Debt d : owing) left.put(d, state.debtToBase(d, state.debtStatus(d).balance));
        for (Expense e : byDate) {
            String payee = PayeeNames.key(e.getDescription());
            if (payee.isEmpty() || cameIn(e) || e.isExcluded() || e.getDebtId() != null) continue;
            List<Debt> paidHere = owing.stream().filter(d -> !e.getDate().isBefore(d.getStartDate()) && linkedTo(d.getId()).stream()
                .anyMatch(p -> !cameIn(p) && payee.equals(PayeeNames.key(p.getDescription())))).toList();
            if (paidHere.size() != 1) continue;
            Debt loan = paidHere.get(0);
            double amount = state.toBase(e);
            if (amount > left.get(loan) + CENT || !counted(ledger, payee, loan).isEmpty()) continue;
            left.merge(loan, -amount, Double::sum);
            e.setDebtId(loan.getId());
            if (received(loan.getId())) {
                e.setExcluded(true);
                total += amount;
            }
        }
        return total;
    }

    // ------------------------------------------------------------ the list of loans

    /** Adds a loan or takes it away, together with the payments recorded for it by hand. */
    private final class DebtCommand implements Command {
        private final String id;
        private final boolean add;
        private Debt debt;
        private int at = Integer.MAX_VALUE;
        private List<DebtPayment> payments = List.of();

        DebtCommand(Debt debt, boolean add) {
            this.id = debt.getId();
            this.debt = debt;
            this.add = add;
        }

        @Override public void execute() {
            String problem = add ? put() : take();
            if (problem != null) throw new IllegalArgumentException(problem);
        }

        @Override public void undo() {
            String problem = add ? take() : put();
            if (problem != null) System.err.println(problem);
        }

        private String put() {
            List<Debt> debts = new ArrayList<>(state.getDebts());
            debts.add(Math.min(at, debts.size()), debt);
            List<DebtPayment> all = new ArrayList<>(state.getDebtPayments());
            all.addAll(payments);
            return save(debts, all);
        }

        private String take() {
            Debt now = byId(state, id); // it may have been renamed since
            if (now == null) return null;
            debt = now;
            at = state.getDebts().indexOf(now);
            payments = state.getDebtPayments().stream().filter(p -> id.equals(p.getDebtId())).toList();
            List<Debt> debts = new ArrayList<>(state.getDebts());
            debts.remove(now);
            List<DebtPayment> others = new ArrayList<>(state.getDebtPayments());
            others.removeAll(payments);
            return save(debts, others);
        }

        /** Saved before it's shown, so a failed save changes nothing. */
        private String save(List<Debt> debts, List<DebtPayment> all) {
            try {
                state.getStorage().saveDebts(debts);
                state.getStorage().saveDebtPayments(all);
            } catch (IOException e) {
                return "Couldn't save: " + e.getMessage();
            }
            state.getDebts().setAll(debts);
            state.getDebtPayments().setAll(all);
            return null;
        }
    }
}
