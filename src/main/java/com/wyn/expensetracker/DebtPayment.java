package com.wyn.expensetracker;

import java.time.LocalDate;

public class DebtPayment {
    private final String debtId;
    private final double amount;
    private final LocalDate date;
    private final String note;
    /** The transaction this was found on, or null when it was recorded by hand. */
    private final Expense transaction;

    public DebtPayment(String debtId, double amount, LocalDate date, String note) { this(debtId, amount, date, note, null); }

    DebtPayment(String debtId, double amount, LocalDate date, String note, Expense transaction) {
        this.debtId = debtId;
        this.amount = amount;
        this.date = date;
        this.note = note;
        this.transaction = transaction;
    }

    public String getDebtId() { return debtId; }
    public double getAmount() { return amount; }
    public LocalDate getDate() { return date; }
    public String getNote() { return note; }
    Expense getTransaction() { return transaction; }
}
