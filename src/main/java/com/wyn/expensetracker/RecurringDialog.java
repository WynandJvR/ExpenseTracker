package com.wyn.expensetracker;

import javafx.collections.FXCollections;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;

import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/** Forms for repeating bills and income: a whole series, one date of it, or a series made from a transaction. */
final class RecurringDialog {
    static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    private RecurringDialog() {}

    // ------------------------------------------------------------ the series

    /** @param editing the series to change, or null to add one */
    static void open(SharedState state, RecurringExpense editing) {
        TextField description = new TextField();
        form(state, editing, description).show(description);
    }

    static FormDialog form(SharedState state, RecurringExpense editing, TextField description) {
        TextField amount = new TextField();
        amount.setPromptText("0.00");
        description.setPromptText("e.g. Netflix, rent, salary");
        ComboBox<String> category = categories(state, editing == null ? null : editing.getCategory());
        ComboBox<RecurrenceType> repeats = frequencies(RecurrenceType.MONTHLY);
        ComboBox<TransactionType> kind = new ComboBox<>(
            FXCollections.observableArrayList(TransactionType.SPENDING, TransactionType.INCOME));
        kind.setValue(TransactionType.SPENDING);
        DatePicker starts = new DatePicker(LocalDate.now());
        DatePicker ends = new DatePicker();
        ends.setPromptText("Never");
        if (editing != null) {
            amount.setText(UIUtils.formatAmountForEdit(editing.getAmount()));
            description.setText(editing.getDescription());
            repeats.setValue(editing.getFrequency());
            starts.setValue(editing.getDate());
            ends.setValue(editing.getEndDate());
            TransactionType now = TransactionType.of(editing);
            if (!kind.getItems().contains(now)) kind.getItems().add(now);
            kind.setValue(now);
        }

        return new FormDialog(state.getStage(), editing == null ? "Add a recurring item" : "Edit recurring item",
            editing == null ? "Add" : "Save")
            .add(FormDialog.field("Description", description))
            .row(FormDialog.field("Amount", amount), FormDialog.field("Counts as", kind))
            .row(FormDialog.field("Category", category), FormDialog.field("Repeats", repeats))
            .row(FormDialog.field("Starts", starts), FormDialog.field("Ends (optional)", ends))
            .onSubmit(() -> {
                Double value = UIUtils.parseAmount(amount.getText());
                if (value == null || value <= 0) return "Enter an amount, like 199.00.";
                String cat = typed(category);
                if (cat.isEmpty()) return "Choose a category.";
                if (starts.getValue() == null) return "Choose when it starts.";
                if (ends.getValue() != null && ends.getValue().isBefore(starts.getValue())) {
                    return "It can't end before it starts.";
                }
                RecurringExpense series = new RecurringExpense(value, cat, starts.getValue(),
                    description.getText() == null ? "" : description.getText().trim(), repeats.getValue(), ends.getValue());
                RecurringController.copyNonFormFields(editing, series);
                kind.getValue().applyTo(series);
                String problem = run(state, List.of(editing == null ? new AddExpenseCommand(state.getManager(), series)
                    : new UpdateRecurringExpenseCommand(state.getManager(), editing, series)), cat);
                if (problem == null) state.confirmWithUndo(editing == null ? "Recurring item added" : "Recurring item updated");
                return problem;
            });
    }

    /**
     * Runs changes to recurring series as one undoable step and saves them.
     * @return what went wrong (nothing is changed then), or null
     */
    static String run(SharedState state, List<? extends Command> steps, String category) {
        ExpenseManager manager = state.getManager();
        try {
            manager.executeCommand(steps.size() == 1 ? steps.get(0) : new CompositeCommand(steps));
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        boolean newCategory = category != null && !state.getCategories().contains(category);
        if (newCategory) state.getCategories().add(category);
        try {
            manager.generateRecurringExpenses(LocalDate.now());
            state.saveExpenses();
            state.saveRecurringOverrides();
            if (newCategory) state.getStorage().saveCategories(state.getCategories());
        } catch (IOException e) {
            manager.rollbackLastCommand();
            if (newCategory) state.getCategories().remove(category);
            state.requestRefresh();
            return "Couldn't save: " + e.getMessage();
        }
        state.requestRefresh();
        return null;
    }

    // ------------------------------------------------------------ one date of a series

    static void editOccurrence(SharedState state, Expense occurrence) {
        TextField amount = new TextField(UIUtils.formatAmountForEdit(occurrence.getAmount()));
        TextField description = new TextField(occurrence.getDescription());
        ComboBox<String> category = categories(state, occurrence.getCategory());
        new FormDialog(state.getStage(), "Edit " + occurrence.getDate().format(DAY) + " only", "Save")
            .note("This is one date of a recurring item. The other dates stay as they are; "
                + "to change them all, edit it on the Recurring screen.")
            .row(FormDialog.field("Amount", amount), FormDialog.field("Category", category))
            .add(FormDialog.field("Description", description))
            .onSubmit(() -> {
                Double value = UIUtils.parseAmount(amount.getText());
                if (value == null || value <= 0) return "Enter an amount, like 199.00.";
                if (typed(category).isEmpty()) return "Choose a category.";
                try {
                    state.getManager().editOccurrence(occurrence, value, typed(category), description.getText().trim());
                    state.saveRecurringOverrides();
                } catch (Exception e) {
                    return "Couldn't save: " + e.getMessage();
                }
                state.requestRefresh();
                Toast.show("Changed for " + occurrence.getDate().format(DAY) + " only");
                return null;
            })
            .show(amount);
    }

    // ------------------------------------------------------------ a series from a transaction

    static void repeat(SharedState state, Expense expense) {
        ComboBox<RecurrenceType> repeats = frequencies(RecurrenceType.MONTHLY);
        DatePicker ends = new DatePicker();
        ends.setPromptText("Never");
        Label note = Ui.wrapped("", "muted-text");
        Runnable explain = () -> note.setText("This transaction stays as it is. The next one is expected on "
            + start(state, expense, repeats).format(DAY) + ".");
        repeats.valueProperty().addListener((obs, was, now) -> explain.run());
        explain.run();
        String name = expense.getDescription() == null || expense.getDescription().isBlank()
            ? expense.getCategory() : expense.getDescription();

        new FormDialog(state.getStage(), "“" + UIUtils.truncate(name, 40) + "” repeats", "Track it")
            .row(FormDialog.field("Repeats", repeats), FormDialog.field("Ends (optional)", ends))
            .add(note)
            .onSubmit(() -> {
                // Keep this transaction as it is and start the series at the next one, so nothing is
                // counted twice. For an imported one, also past everything imported so far: those
                // months come from the statements, not from the series.
                LocalDate start = start(state, expense, repeats);
                if (ends.getValue() != null && ends.getValue().isBefore(start)) {
                    return "It can't end before it starts on " + start.format(DAY) + ".";
                }
                RecurringExpense series = RecurringController.recurringFrom(expense, repeats.getValue(), ends.getValue(), start);
                String problem = run(state, List.of(new AddExpenseCommand(state.getManager(), series)), null);
                if (problem == null) state.confirmWithUndo("Now tracked as recurring from " + start.format(DAY));
                return problem;
            })
            .show(repeats);
    }

    private static LocalDate start(SharedState state, Expense expense, ComboBox<RecurrenceType> repeats) {
        return RecurringController.makeRecurringStart(expense, repeats.getValue(), state.getManager().getExpenses());
    }

    // ------------------------------------------------------------ fields

    private static ComboBox<String> categories(SharedState state, String selected) {
        ComboBox<String> box = new ComboBox<>(FXCollections.observableArrayList(state.getSortedCategories()));
        box.setEditable(true);
        box.setPromptText("Choose or type a new one");
        box.setValue(selected);
        return box;
    }

    /** What's in an editable dropdown, whether picked or typed. */
    private static String typed(ComboBox<String> box) {
        String text = box.getEditor().getText();
        return text == null ? "" : text.trim();
    }

    private static ComboBox<RecurrenceType> frequencies(RecurrenceType selected) {
        ComboBox<RecurrenceType> box = new ComboBox<>(FXCollections.observableArrayList(RecurrenceType.values()));
        box.setConverter(new StringConverter<>() {
            @Override public String toString(RecurrenceType t) { return t == null ? "" : t.label(); }
            @Override public RecurrenceType fromString(String s) { return null; }
        });
        box.setValue(selected);
        return box;
    }
}
