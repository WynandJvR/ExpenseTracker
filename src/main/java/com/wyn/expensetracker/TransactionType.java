package com.wyn.expensetracker;

/** How a transaction counts. One choice for the user instead of three separate flags. */
enum TransactionType {
    SPENDING("Spending"),
    INCOME("Income"),
    REFUND("Refund"),
    /** Moves between the user's own accounts, and anything else they want left out of totals. */
    NOT_COUNTED("Transfer (not counted)");

    private final String label;

    TransactionType(String label) { this.label = label; }

    @Override public String toString() { return label; }

    static TransactionType of(Expense e) {
        if (e.isExcluded()) return NOT_COUNTED;
        if (e.isRefund()) return REFUND;
        return e.isIncome() ? INCOME : SPENDING;
    }

    /**
     * Changes a category, keeping "counted" in step: moves between the user's own accounts aren't
     * counted, and stop being left out once they turn out to be something else.
     */
    static void recategorize(Expense e, String category) {
        String was = e.getCategory();
        if (category.equals(was)) return;
        e.setCategory(category);
        if (TransactionClassifier.TRANSFERS.equals(category)) e.setExcluded(true);
        else if (TransactionClassifier.TRANSFERS.equals(was)) e.setExcluded(e.getDebtId() != null);
    }

    void applyTo(Expense e) {
        if (of(e) == this) return;
        e.setExcluded(this == NOT_COUNTED);
        // A row left out of totals keeps its direction, so statements and exports still read right.
        if (this == NOT_COUNTED) return;
        e.setDebtId(null); // the user says it counts, so it isn't part of a loan
        e.setIncome(this == INCOME);
        e.setRefund(this == REFUND);
    }
}
