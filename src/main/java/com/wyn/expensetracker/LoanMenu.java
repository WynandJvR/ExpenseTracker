package com.wyn.expensetracker;

import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.layout.VBox;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** What the user can say about a transaction and a loan, the same wherever it's offered. */
final class LoanMenu {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    private final SharedState state;
    private final Loans loans;

    LoanMenu(SharedState state) {
        this.state = state;
        this.loans = new Loans(state);
    }

    /** The choices that make sense for these transactions; empty when there are none. */
    List<MenuItem> items(List<Expense> rows) {
        List<MenuItem> items = new ArrayList<>();
        if (rows.isEmpty() || rows.stream().anyMatch(e -> e.getRecurringId() != null)) return items;
        if (rows.stream().allMatch(e -> e.getDebtId() != null)) {
            items.add(item("Not part of a loan", () -> release(rows)));
            return items;
        }
        if (rows.stream().anyMatch(e -> e.getDebtId() != null)) return items;
        // The bank doesn't always say which way a transfer went, so those can be either.
        if (rows.stream().allMatch(e -> Loans.cameIn(e) || e.isExcluded())) items.add(borrowItem(rows));
        if (rows.stream().noneMatch(Loans::cameIn)) items.add(payBackItem(rows));
        return items;
    }

    private MenuItem borrowItem(List<Expense> rows) {
        List<Debt> known = loans.borrowed();
        if (known.isEmpty()) return item("I borrowed this", () -> borrow(rows, null));
        Menu menu = new Menu("I borrowed this");
        menu.getItems().add(item("New loan", () -> borrow(rows, null)));
        menu.getItems().add(new SeparatorMenuItem());
        for (Debt d : known) menu.getItems().add(item("Add to " + d.getName(), () -> borrow(rows, d)));
        return menu;
    }

    private MenuItem payBackItem(List<Expense> rows) {
        Menu menu = new Menu("This pays back a loan");
        for (Debt d : loans.owing()) menu.getItems().add(item(d.getName(), () -> payBack(rows, d)));
        if (!menu.getItems().isEmpty()) menu.getItems().add(new SeparatorMenuItem());
        menu.getItems().add(item("A loan that isn't listed yet…", () -> {
            Debt added = DebtDialog.open(state, null);
            if (added != null) payBack(rows, added);
        }));
        return menu;
    }

    private static MenuItem item(String text, Runnable action) {
        MenuItem item = new MenuItem(text);
        item.setMnemonicParsing(false); // a name can have an underscore in it
        item.setOnAction(e -> action.run());
        return item;
    }

    // ------------------------------------------------------------ doing it

    void borrow(List<Expense> rows, Debt into) {
        List<String> before = state.getDebts().stream().map(Debt::getId).toList();
        TransactionActions.Result r = loans.borrow(rows, into);
        Debt loan = into != null ? Loans.byId(state, into.getId())
            : state.getDebts().stream().filter(d -> !before.contains(d.getId())).findFirst().orElse(null);
        report(r, loan == null ? "" : (into == null ? "Added to Debts: " : "Added to ") + loan.getName() + ", " + left(loan));
    }

    /** Marks the payment, first asking about others that went to the same place. */
    void payBack(List<Expense> rows, Debt loan) {
        List<Expense> all = new ArrayList<>(rows);
        if (rows.size() == 1) all.addAll(askAbout(loans.alike(rows.get(0), loan), rows.get(0), loan));
        TransactionActions.Result r = loans.payBack(all, loan);
        report(r, (all.size() == 1 ? "Taken off " : all.size() + " payments taken off ") + loan.getName() + ", " + left(loan));
    }

    void release(List<Expense> rows) {
        List<Debt> ended = loans.endedWithout(rows).stream().filter(Debt::isFromTransactions).toList();
        report(loans.release(rows), ended.isEmpty() ? "No longer part of a loan"
            : "No longer a loan. " + String.join(", ", ended.stream().map(Debt::getName).toList()) + " is gone from Debts");
    }

    private List<Expense> askAbout(List<Expense> others, Expense payment, Debt loan) {
        List<Expense> chosen = new ArrayList<>();
        if (others.isEmpty()) return chosen;
        FormDialog form = askForm(others, payment, loan, chosen);
        form.show(null);
        return chosen;
    }

    /** The question itself, separate from showing it so it can be rendered on its own. */
    FormDialog askForm(List<Expense> others, Expense payment, Debt loan, List<Expense> chosen) {
        Map<Expense, CheckBox> boxes = new LinkedHashMap<>();
        VBox list = new VBox(10);
        for (Expense e : others) {
            CheckBox box = new CheckBox(CurrencyManager.fmt(e.getAmount(), state.getCurrencyManager().resolveExpenseCurrency(e))
                + " on " + e.getDate().format(DAY));
            box.setSelected(true);
            boxes.put(e, box);
            list.getChildren().add(box);
        }
        ScrollPane scroll = new ScrollPane(list);
        scroll.setFitToWidth(true);
        scroll.getStyleClass().add("scroll-pane");
        scroll.setPrefViewportHeight(Math.min(260, 28 * others.size()));
        FormDialog form = new FormDialog(state.getStage(), "Were these repayments too?", "Take them off as well")
            .note((others.size() == 1 ? "Another payment" : others.size() + " other payments") + " went to " + state.title(payment)
                + " since you got " + loan.getName() + ". If they all paid it back, future ones are recognised by themselves.")
            .add(scroll)
            .onSubmit(() -> {
                boxes.forEach((e, box) -> { if (box.isSelected()) chosen.add(e); });
                return null;
            });
        ((Button) form.pane().lookupButton(ButtonType.CANCEL)).setText("Only the one I marked");
        return form;
    }

    private String left(Debt loan) {
        state.syncExpenseList();
        double left = state.debtStatus(loan).balance;
        String currency = CurrencyManager.CURRENCIES.containsKey(loan.getCurrency()) ? loan.getCurrency() : state.getCurrencyManager().getBaseCurrency();
        return left <= 0.005 ? "paid off" : CurrencyManager.fmt(left, currency) + " to pay back";
    }

    private void report(TransactionActions.Result r, String done) {
        if (!r.ok()) Toast.show(r.error());
        else if (r.changed()) state.confirmWithUndo(done);
        else Toast.show("Nothing to change");
    }
}
