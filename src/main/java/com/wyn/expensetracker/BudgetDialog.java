package com.wyn.expensetracker;

import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.Priority;

import java.io.IOException;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

/** Planned income and a monthly budget per category, with budgets suggested from recent spending. */
final class BudgetDialog {
    private static final int MONTHS_TO_AVERAGE = 3;

    private final SharedState state;
    private final YearMonth month;
    private final TextField everyMonth = new TextField();
    private final TextField thisMonth = new TextField();
    private final Map<String, TextField> budgets = new LinkedHashMap<>();

    private BudgetDialog(SharedState state) {
        this.state = state;
        this.month = state.getSelectedYearMonth();
    }

    /** @param category the budget to start on, or null */
    static void open(SharedState state, String category) {
        BudgetDialog dialog = new BudgetDialog(state);
        FormDialog form = dialog.form();
        form.show(category == null ? null : dialog.budgets.get(category));
    }

    static FormDialog form(SharedState state) { return new BudgetDialog(state).form(); }

    private FormDialog form() {
        String monthName = month.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH));
        everyMonth.setText(text(state.getRecurringIncome()));
        everyMonth.setPromptText("e.g. 15000");
        Double planned = state.getIncomes().get(month);
        // 0 is an answer too: no income expected this month.
        thisMonth.setText(planned == null ? "" : planned == 0 ? "0" : text(planned));
        thisMonth.setPromptText("Same as every month");

        Map<String, Double> averages = averageSpend(state, YearMonth.now());
        TreeSet<String> names = new TreeSet<>(SharedState.CATEGORY_ORDER);
        names.addAll(state.getSortedCategories());
        names.addAll(state.getBudgets().keySet());
        names.remove(TransactionClassifier.INCOME);
        names.remove(TransactionClassifier.TRANSFERS);
        // Where the money really goes first; the rest alphabetically.
        List<String> ordered = new ArrayList<>(names);
        ordered.sort((a, b) -> Double.compare(averages.getOrDefault(b, 0.0), averages.getOrDefault(a, 0.0)));

        GridPane grid = new GridPane();
        grid.setHgap(12);
        grid.setVgap(8);
        ColumnConstraints name = new ColumnConstraints();
        name.setHgrow(Priority.ALWAYS);
        grid.getColumnConstraints().add(name);
        int row = 0;
        for (String category : ordered) {
            double suggestion = suggestedBudget(averages.getOrDefault(category, 0.0));
            TextField field = new TextField(text(state.getBudgets().getOrDefault(category, 0.0)));
            field.setPromptText(suggestion > 0 ? "No budget (try " + text(suggestion) + ")" : "No budget");
            field.setPrefWidth(190);
            budgets.put(category, field);
            Label usual = Ui.label(suggestion > 0
                ? "usually " + UIUtils.fmt(averages.get(category), state.getCurrencySymbol()) : "", "faint-text");
            Label label = Ui.label(category);
            label.setLabelFor(field);
            grid.addRow(row++, label, usual, field);
        }
        ScrollPane scroll = new ScrollPane(grid);
        scroll.setFitToWidth(true);
        scroll.setPrefViewportHeight(Math.min(300, row * 44));

        Button fill = Ui.button("Fill in suggestions", "secondary-button", () -> budgets.forEach((category, field) -> {
            double suggestion = suggestedBudget(averages.getOrDefault(category, 0.0));
            if (field.getText().isBlank() && suggestion > 0) field.setText(text(suggestion));
        }));
        fill.setDisable(averages.isEmpty());
        var header = new javafx.scene.layout.HBox(8, Ui.label("Monthly budgets", "card-title"), Ui.spacer(), fill);
        header.setAlignment(Pos.CENTER_LEFT);

        return new FormDialog(state.getStage(), "Budgets and income", "Save")
            .width(600)
            .add(Ui.label("Expected income", "card-title"))
            .note("Used to plan ahead. Once your statements show income for a past month, that's used instead.")
            .row(FormDialog.field("Every month", everyMonth), FormDialog.field("Only " + monthName, thisMonth))
            .add(header, scroll)
            .onSubmit(this::save);
    }

    private String save() {
        Double every = amount(everyMonth), once = amount(thisMonth);
        if (every == null || once == null) return "Income needs to be an amount, or empty.";
        Map<String, Double> updated = new HashMap<>(state.getBudgets()); // keeps any that aren't on the form
        updated.keySet().removeAll(budgets.keySet());
        for (Map.Entry<String, TextField> e : budgets.entrySet()) {
            Double budget = amount(e.getValue());
            if (budget == null) return "The budget for " + e.getKey() + " needs to be an amount, or empty.";
            if (budget > 0) updated.put(e.getKey(), budget);
        }
        Map<YearMonth, Double> incomes = new HashMap<>(state.getIncomes());
        if (thisMonth.getText() == null || thisMonth.getText().isBlank()) incomes.remove(month);
        else incomes.put(month, once);
        try {
            state.getStorage().saveRecurringIncome(every);
            state.getStorage().saveIncomes(incomes);
            state.getStorage().saveBudgets(updated);
        } catch (IOException e) {
            return "Couldn't save: " + e.getMessage();
        }
        state.setRecurringIncome(every);
        state.getIncomes().clear();
        state.getIncomes().putAll(incomes);
        state.getBudgets().clear();
        state.getBudgets().putAll(updated);
        state.invalidateSpendCache();
        state.requestRefresh();
        Toast.show("Budgets and income saved");
        return null;
    }

    /** 0 when empty, null when it isn't an amount. */
    private static Double amount(TextField field) {
        if (field.getText() == null || field.getText().isBlank()) return 0.0;
        Double value = Amounts.parse(field.getText());
        return value == null || value < 0 || !Double.isFinite(value) ? null : value;
    }

    private static String text(double amount) { return amount > 0 ? UIUtils.formatAmountForEdit(amount) : ""; }

    /** Average monthly spend per category over the last few full months that have transactions. */
    static Map<String, Double> averageSpend(SharedState state, YearMonth now) {
        Map<String, Double> totals = new HashMap<>();
        int months = 0;
        for (int back = 1; back <= 12 && months < MONTHS_TO_AVERAGE; back++) {
            List<Expense> items = state.expensesInMonth(now.minusMonths(back));
            if (items.stream().noneMatch(e -> e.getRecurringId() == null)) continue;
            months++;
            state.spendByCategory(items).forEach((category, spent) -> totals.merge(category, spent, Double::sum));
        }
        int counted = months;
        totals.replaceAll((category, total) -> total / counted);
        totals.values().removeIf(average -> average < 1);
        return totals;
    }

    /** The average rounded up to a number someone would pick: 1 234 becomes 1 250. */
    static double suggestedBudget(double average) {
        double step = average < 500 ? 10 : average < 5000 ? 50 : 100;
        return Math.ceil(average / step - 1e-9) * step;
    }
}
