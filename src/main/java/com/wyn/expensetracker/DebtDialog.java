package com.wyn.expensetracker;

import javafx.scene.control.DatePicker;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Forms for a loan and for a payment towards it. */
final class DebtDialog {
    private static final String KEYWORD_HELP = "Imported transactions containing this text, on or after the start "
        + "date, count as payments. Without any payments the balance is estimated from the schedule.";

    private DebtDialog() {}

    /**
     * @param editing the debt to change, or null to add one
     * @return the debt as saved, or null when nothing was
     */
    static Debt open(SharedState state, Debt editing) {
        TextField name = new TextField();
        List<Debt> before = List.copyOf(state.getDebts());
        form(state, editing, name).show(name);
        return state.getDebts().stream().filter(d -> !before.contains(d)).findFirst().orElse(null);
    }

    static FormDialog form(SharedState state, Debt editing, TextField name) {
        TextField principal = new TextField();
        TextField rate = new TextField();
        TextField term = new TextField();
        TextField payment = new TextField();
        TextField keyword = new TextField();
        DatePicker starts = new DatePicker(LocalDate.now());
        name.setPromptText("e.g. Car loan");
        principal.setPromptText("e.g. 180000");
        rate.setPromptText("0 if interest-free");
        term.setPromptText("Empty if there's no fixed term");
        keyword.setPromptText("e.g. VEHICLE FIN 1234");
        if (editing != null) {
            name.setText(editing.getName());
            principal.setText(UIUtils.formatAmountForEdit(editing.getPrincipal()));
            rate.setText(String.valueOf(editing.getAnnualRate()));
            term.setText(editing.hasTerm() ? String.valueOf(editing.getTermMonths()) : "");
            // These follow from the transactions marked as this loan.
            principal.setDisable(editing.isFromTransactions());
            starts.setDisable(editing.isFromTransactions());
            starts.setValue(editing.getStartDate());
            keyword.setText(editing.getPaymentKeyword() == null ? "" : editing.getPaymentKeyword());
            // Only spelled out when it differs from the calculated one, which then follows the other fields.
            if (Math.abs(editing.getMonthlyPayment() - editing.calculateMonthlyPayment()) >= 0.005 && editing.getMonthlyPayment() > 0) {
                payment.setText(UIUtils.formatAmountForEdit(editing.getMonthlyPayment()));
            }
        }

        String symbol = editing != null && CurrencyManager.CURRENCIES.containsKey(editing.getCurrency())
            ? CurrencyManager.getSymbol(editing.getCurrency()) : state.getCurrencySymbol();
        Label cost = Ui.wrapped("", "muted-text");
        Runnable preview = () -> {
            Debt terms = terms(principal, rate, term);
            double monthly = terms == null ? 0 : terms.calculateMonthlyPayment();
            payment.setPromptText(terms == null ? "Calculated for you" : !terms.hasTerm() ? "Whenever you can" : UIUtils.formatAmountForEdit(monthly));
            cost.setText(terms == null || !terms.hasTerm() ? "" : UIUtils.fmt(monthly, symbol) + " a month, "
                + UIUtils.fmt(Math.max(0, monthly * terms.getTermMonths() - terms.getPrincipal()), symbol) + " interest in total.");
        };
        for (TextField f : List.of(principal, rate, term)) f.textProperty().addListener((obs, was, now) -> preview.run());
        preview.run();

        FormDialog form = new FormDialog(state.getStage(), editing == null ? "Add a debt" : "Edit debt", editing == null ? "Add" : "Save")
            .add(FormDialog.field("Name", name))
            .row(FormDialog.field("Amount borrowed", principal), FormDialog.field("Interest (% a year)", rate))
            .row(FormDialog.field("Term (months, optional)", term), FormDialog.field("Started", starts))
            .add(FormDialog.field("Monthly payment (optional)", payment), cost);
        // Payments on a loan made from transactions are marked on the transactions too.
        if (editing == null || !editing.isFromTransactions()) {
            form.add(FormDialog.field("Text on your statement (optional)", keyword), Ui.wrapped(KEYWORD_HELP, "faint-text"));
        }
        return form.onSubmit(() -> {
                if (name.getText().isBlank()) return "Give the debt a name.";
                Debt terms = terms(principal, rate, term);
                if (terms != null && !terms.hasTerm() && terms.getAnnualRate() > 0) return "A loan with interest needs a term, to work out what is still owed.";
                if (terms == null) return "Check the amount, interest and term: they need to be numbers above zero (interest can be 0).";
                if (starts.getValue() == null) return "Choose when it started.";
                boolean open = payment.getText().isBlank() && !terms.hasTerm();
                Double monthly = payment.getText().isBlank() ? Double.valueOf(terms.calculateMonthlyPayment())
                    : UIUtils.parseAmount(payment.getText());
                if (monthly == null || monthly <= 0 && !open) return "The monthly payment needs to be an amount, or empty.";

                Debt debt = new Debt(editing == null ? UUID.randomUUID().toString().substring(0, 8) : editing.getId(),
                    name.getText().trim(), terms.getPrincipal(), terms.getAnnualRate(), terms.getTermMonths(),
                    starts.getValue(), editing == null ? "MONTHLY" : editing.getPaymentFrequency(), monthly,
                    editing == null ? state.getCurrencyManager().getBaseCurrency() : editing.getCurrency());
                if (!terms.hasTerm()) {
                    debt = Debt.withoutTerm(debt.getId(), debt.getName(), debt.getPrincipal(), debt.getStartDate(), debt.getCurrency());
                    debt.setMonthlyPayment(monthly);
                    debt.setFromTransactions(editing != null && editing.isFromTransactions());
                }
                debt.setPaymentKeyword(keyword.getText());
                List<Debt> debts = new ArrayList<>(state.getDebts());
                if (editing == null) debts.add(debt); else debts.set(debts.indexOf(editing), debt);
                String problem = save(state, debts, null);
                if (problem == null) Toast.show(editing == null ? "Debt added" : "Debt updated");
                return problem;
            });
    }

    /** The loan's terms as typed, or null while they don't make a loan. */
    private static Debt terms(TextField principal, TextField rate, TextField term) {
        Double borrowed = UIUtils.parseAmount(principal.getText());
        String percent = rate.getText().replace("%", "").trim();
        Double interest = parsePercent(percent);
        if (borrowed == null || borrowed <= 0 || interest == null || interest < 0
            || !term.getText().isBlank() && !UIUtils.isPositiveInt(term.getText())) return null;
        if (term.getText().isBlank()) {
            Debt open = Debt.withoutTerm("", "", borrowed, LocalDate.now(), null);
            open.setAnnualRate(interest);
            return open;
        }
        return new Debt("", "", borrowed, interest, Integer.parseInt(term.getText().trim()), LocalDate.now(), "MONTHLY", 0, null);
    }

    /** A rate, not money: "11,125" is 11.125%, never eleven thousand. Null if it isn't one. */
    static Double parsePercent(String typed) {
        if (typed.isEmpty()) return 0.0;
        if (!typed.matches("\\d{1,3}([.,]\\d+)?")) return null;
        return Double.valueOf(typed.replace(',', '.'));
    }

    static void recordPayment(SharedState state, Debt debt) {
        double usual = debt.getMonthlyPayment() > 0 ? debt.getMonthlyPayment() : debt.calculateMonthlyPayment();
        TextField amount = new TextField(UIUtils.formatAmountForEdit(usual > 0 ? usual : state.debtStatus(debt).balance));
        DatePicker date = new DatePicker(LocalDate.now());
        TextField note = new TextField();
        new FormDialog(state.getStage(), "Payment towards " + debt.getName(), "Record")
            .row(FormDialog.field("Amount", amount), FormDialog.field("Date", date))
            .add(FormDialog.field("Note (optional)", note))
            .onSubmit(() -> {
                Double paid = UIUtils.parseAmount(amount.getText());
                if (paid == null || paid <= 0) return "Enter the amount you paid.";
                if (date.getValue() == null) return "Choose a date.";
                List<DebtPayment> payments = new ArrayList<>(state.getDebtPayments());
                payments.add(new DebtPayment(debt.getId(), paid, date.getValue(), note.getText().trim()));
                String problem = save(state, null, payments);
                if (problem == null) Toast.show("Payment recorded");
                return problem;
            })
            .show(amount);
    }

    /**
     * Saves first, so what's on screen is always what's in the files.
     * @param debts    the new list, or null if unchanged
     * @param payments the new list, or null if unchanged
     */
    static String save(SharedState state, List<Debt> debts, List<DebtPayment> payments) {
        try {
            if (debts != null) state.getStorage().saveDebts(debts);
            if (payments != null) state.getStorage().saveDebtPayments(payments);
        } catch (IOException e) {
            return "Couldn't save: " + e.getMessage();
        }
        if (debts != null) state.getDebts().setAll(debts);
        if (payments != null) state.getDebtPayments().setAll(payments);
        state.requestRefresh();
        return null;
    }
}
