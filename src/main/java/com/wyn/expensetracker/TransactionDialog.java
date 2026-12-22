package com.wyn.expensetracker;

import javafx.collections.FXCollections;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** The one form for adding and editing a transaction. Suggests a category from the description. */
final class TransactionDialog {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    private final SharedState state;
    private final TransactionActions actions;
    private final Expense editing; // null when adding

    private final TextField amount = new TextField();
    private final ComboBox<String> currency = new ComboBox<>();
    private final TextField description = new TextField();
    private final ComboBox<String> category = new ComboBox<>();
    private final DatePicker date = new DatePicker(LocalDate.now());
    private final ComboBox<TransactionType> type =
        new ComboBox<>(FXCollections.observableArrayList(TransactionType.values()));
    private final Label suggestion = Ui.label("", "faint-text");
    /** What it counted as before the Transfers category changed that; null once the user decides. */
    private TransactionType beforeTransfer;
    /** The type is changing because of the category, so it mustn't suggest a category in turn. */
    private boolean followingCategory;

    /** The category the app filled in; anything else in the field is the user's own choice. */
    private String suggested = "";

    private TransactionDialog(SharedState state, TransactionActions actions, Expense editing) {
        this.state = state;
        this.actions = actions;
        this.editing = editing;
    }

    static void add(SharedState state, TransactionActions actions) {
        new TransactionDialog(state, actions, null).open();
    }

    static void edit(SharedState state, TransactionActions actions, Expense expense) {
        new TransactionDialog(state, actions, expense).open();
    }

    private void open() { form().show(editing == null ? amount : description); }

    /** The form itself, separate from showing it so it can be rendered on its own. */
    FormDialog form() {
        String base = state.getCurrencyManager().getBaseCurrency();
        amount.setPromptText("0.00");
        description.setPromptText("e.g. Checkers, fuel, lunch with Sam");
        category.setEditable(true);
        category.setPromptText("Choose or type a new one");
        category.setItems(FXCollections.observableArrayList(state.getSortedCategories()));
        currency.setItems(FXCollections.observableArrayList(CurrencyManager.getCurrencyCodes()));
        currency.setValue(base);
        currency.setMinWidth(90);
        type.setValue(TransactionType.SPENDING);

        if (editing != null) {
            amount.setText(UIUtils.formatAmountForEdit(editing.getAmount()));
            description.setText(editing.getDescription());
            category.setValue(editing.getCategory());
            date.setValue(editing.getDate());
            type.setValue(TransactionType.of(editing));
            currency.setValue(state.getCurrencyManager().resolveExpenseCurrency(editing));
            if (editing.isExcluded() && TransactionClassifier.TRANSFERS.equals(editing.getCategory())) {
                beforeTransfer = editing.isRefund() ? TransactionType.REFUND
                    : editing.isIncome() ? TransactionType.INCOME : TransactionType.SPENDING;
            }
        } else {
            description.textProperty().addListener((obs, was, now) -> suggestCategory());
            type.valueProperty().addListener((obs, was, now) -> { if (!followingCategory) suggestCategory(); });
        }
        category.valueProperty().addListener((obs, was, now) -> {
            if (TransactionClassifier.TRANSFERS.equals(now)) {
                if (type.getValue() == TransactionType.NOT_COUNTED) return;
                TransactionType before = type.getValue();
                followCategory(TransactionType.NOT_COUNTED);
                beforeTransfer = before;
            } else if (beforeTransfer != null) {
                followCategory(beforeTransfer);
            }
        });
        type.valueProperty().addListener((obs, was, now) -> beforeTransfer = null);

        HBox.setHgrow(amount, Priority.ALWAYS);
        FormDialog form = new FormDialog(state.getStage(), editing == null ? "Add transaction" : "Edit transaction",
            editing == null ? "Add" : "Save");
        var categoryField = FormDialog.field("Category", category);
        categoryField.getChildren().add(suggestion);
        Ui.show(suggestion, false);
        return form.row(FormDialog.field("Amount", new HBox(6, currency, amount)), FormDialog.field("Counts as", type))
            .add(FormDialog.field("Description", description))
            .row(categoryField, FormDialog.field("Date", date))
            .onSubmit(this::save);
    }

    private void followCategory(TransactionType now) {
        followingCategory = true;
        type.setValue(now);
        followingCategory = false;
    }

    private void suggestCategory() {
        String typed = category.getEditor().getText();
        if (typed != null && !typed.isBlank() && !typed.equals(suggested)) return; // the user chose one
        String guess = type.getValue() == TransactionType.INCOME ? TransactionClassifier.INCOME
            : TransactionActions.suggestCategory(description.getText(), state.getCategorizationRules(),
                state.getManager().getExpenses());
        suggested = guess == null ? "" : guess;
        category.setValue(guess);
        category.getEditor().setText(suggested);
        suggestion.setText("Suggested from your description");
        Ui.show(suggestion, guess != null && type.getValue() != TransactionType.INCOME);
    }

    /** @return what's wrong, or null once saved */
    private String save() {
        Double value = UIUtils.parseAmount(amount.getText());
        if (value == null || value <= 0) return "Enter an amount, like 149.90.";
        String cat = category.getEditor().getText() == null ? "" : category.getEditor().getText().trim();
        if (cat.isEmpty()) cat = TransactionClassifier.UNCATEGORIZED;
        category.setValue(cat); // typed but not confirmed with Enter: it still decides how this counts
        if (date.getValue() == null) return "Choose a date.";
        String desc = description.getText() == null ? "" : description.getText().trim();
        String base = state.getCurrencyManager().getBaseCurrency();

        Expense updated = editing == null ? new Expense(value, cat, date.getValue(), desc)
            : TransactionActions.copy(editing, value, cat, date.getValue(), desc);
        type.getValue().applyTo(updated);
        if (!currency.getValue().equals(state.getCurrencyManager().resolveExpenseCurrency(updated))) {
            updated.setCurrency(currency.getValue().equals(base) ? null : currency.getValue());
        }
        TransactionActions.Result result = editing == null ? actions.add(updated) : actions.edit(editing, updated);
        if (!result.ok()) return result.error();
        state.confirmWithUndo(editing == null
            ? "Added " + CurrencyManager.fmt(value, currency.getValue()) + " to " + cat + " on " + date.getValue().format(DAY)
            : "Saved" + alsoMoved(result, cat));
        return null;
    }

    /** " and moved 4 similar transactions to Groceries", or nothing. */
    static String alsoMoved(TransactionActions.Result result, String category) {
        int n = result.alsoMoved();
        if (n < 0) return "";
        return n == 0 ? ". Future imports will use " + category
            : " and moved " + n + " similar transaction" + (n == 1 ? "" : "s") + " to " + category;
    }
}
