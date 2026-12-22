package com.wyn.expensetracker;

public class EditExpenseCommand implements Command {
    private final ExpenseManager manager;
    private final Expense oldExpense;
    private final Expense newExpense;
    /** Receipts are attached outside the undo history, so one added since has to survive an undo. */
    private String receipt;

    public EditExpenseCommand(ExpenseManager manager, Expense oldExpense, Expense newExpense) {
        this.manager = manager;
        this.oldExpense = oldExpense;
        this.newExpense = newExpense;
        this.receipt = newExpense.getReceiptPath();
    }

    @Override
    public void execute() {
        carryReceipt(oldExpense, newExpense);
        manager.replaceExpense(oldExpense, newExpense);
    }

    @Override
    public void undo() {
        carryReceipt(newExpense, oldExpense);
        // Restoring the original record: don't re-validate it (it may be legacy data).
        manager.replaceExpenseUnchecked(newExpense, oldExpense);
    }

    private void carryReceipt(Expense from, Expense to) {
        if (java.util.Objects.equals(from.getReceiptPath(), receipt)) return;
        receipt = from.getReceiptPath();
        to.setReceiptPath(receipt);
    }
}
