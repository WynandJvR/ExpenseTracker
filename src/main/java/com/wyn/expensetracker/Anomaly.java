package com.wyn.expensetracker;

import java.time.LocalDate;

public class Anomaly {
    public enum AnomalyType {
        AMOUNT_OUTLIER, NEW_CATEGORY, SPENDING_SPIKE, LARGE_TRANSACTION,
        /** A subscription/debit order charged at a different price than usual. */
        PRICE_CHANGE,
        /** The same amount at the same merchant twice within a few days. */
        DUPLICATE_CHARGE,
        /** A fee for something that bounced, was declined or was late. */
        PENALTY_FEE,
        /** The first debit order by a company that never collected money before. */
        NEW_DEBIT_ORDER
    }

    private final AnomalyType type;
    private final String message;
    private final Expense expense;
    private final LocalDate date;
    private final double severity; // 0.0-1.0
    private final String subject;  // e.g. the category for NEW_CATEGORY; part of the dismiss key
    private String reason;
    private boolean decrease;

    public Anomaly(AnomalyType type, String message, Expense expense, LocalDate date, double severity) {
        this(type, message, expense, date, severity, null);
    }

    public Anomaly(AnomalyType type, String message, Expense expense, LocalDate date, double severity,
                   String subject) {
        this.type = type;
        this.message = message;
        this.expense = expense;
        this.date = date;
        this.severity = severity;
        this.subject = subject;
    }

    /** Sets the short reason shown next to the transaction itself, which already gives the payee, date and amount. */
    Anomaly because(String reason) {
        this.reason = reason;
        return this;
    }

    /** Marks a price change as a drop. */
    Anomaly asDecrease(boolean decrease) {
        this.decrease = decrease;
        return this;
    }

    /** False for a price that went down, which is nobody's problem. */
    boolean isIncrease() { return !decrease; }

    /** Why this transaction stands out, without repeating the transaction. */
    public String getReason() { return reason != null ? reason : message; }

    public String getSubject() { return subject; }

    public AnomalyType getType() { return type; }
    public String getMessage() { return message; }
    public Expense getExpense() { return expense; }
    public LocalDate getDate() { return date; }
    public double getSeverity() { return severity; }

    public String getDismissKey() {
        if (expense != null) {
            String desc = expense.getDescription() != null ? expense.getDescription() : "";
            return type.name() + ":" + expense.getAmount() + ":" + expense.getDate() + ":" + desc.hashCode();
        }
        // Without a subject, two NEW_CATEGORY alerts in the same month would share a key
        // and dismissing one would hide the other.
        return type.name() + ":" + date + (subject != null ? ":" + subject : "");
    }
}
