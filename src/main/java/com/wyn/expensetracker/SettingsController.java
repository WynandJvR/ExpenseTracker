package com.wyn.expensetracker;

import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.fxml.FXML;
import javafx.scene.control.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** The Settings screen: base currency, exchange rates and the list of categories. */
public class SettingsController {

    private static final java.util.Set<String> BUILT_IN = java.util.Set.of(TransactionClassifier.TRANSFERS,
        TransactionClassifier.INCOME, TransactionClassifier.UNCATEGORIZED);

    @FXML private ComboBox<String> currencyCombo;

    @FXML private TableView<CategoryStat> categoryTable;
    @FXML private TableColumn<CategoryStat, String> catNameColumn;
    @FXML private TableColumn<CategoryStat, String> catCountColumn;
    @FXML private Button renameCategoryButton;
    @FXML private Button deleteCategoryButton;
    @FXML private Label messageLabel;

    private SharedState state;
    private boolean initialized = false;
    private boolean suppressCurrencyListener = false;
    private final ObservableList<CategoryStat> categoryStats = FXCollections.observableArrayList();

    public void init(SharedState state) {
        this.state = state;
        if (initialized) return;
        initialized = true;
        Ui.hideWhenEmpty(messageLabel);
        setupCurrency();
        setupCategories();
    }

    /** Refreshes displayed state (currency value, category usage counts) after data/profile changes. */
    public void refresh() {
        if (state == null) return;
        refreshCurrencyValue();
        refreshCategoryStats();
    }

    // ======================== CURRENCY ========================

    private void setupCurrency() {
        currencyCombo.setItems(FXCollections.observableArrayList(CurrencyManager.getCurrencyCodes()));
        currencyCombo.setCellFactory(lv -> new ListCell<String>() {
            @Override protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : CurrencyManager.getDisplayName(item));
            }
        });
        currencyCombo.setButtonCell(new ListCell<String>() {
            @Override protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : CurrencyManager.getDisplayName(item));
            }
        });
        refreshCurrencyValue();
        currencyCombo.valueProperty().addListener((obs, oldVal, newVal) -> {
            if (suppressCurrencyListener || newVal == null) return;
            changeBaseCurrency(newVal);
        });
    }

    /**
     * Switches the base currency without changing what existing data means:
     * <ul>
     *   <li>records with no explicit currency (i.e. "base") are stamped with the OLD base code,
     *       so a R100 expense doesn't silently become $100;</li>
     *   <li>amounts that are implicitly in the base currency (planned incomes, the recurring
     *       income default, budgets, savings goals and their contributions) are converted
     *       with the old&rarr;new rate. Debts keep their own (stamped) currency.</li>
     *   <li>stored exchange rates (relative to the old base) are re-expressed relative to the
     *       new base, or cleared with a warning if there's no rate for the new base.</li>
     * </ul>
     * If there are base-currency amounts to convert but no rate for the new base is
     * configured, the change is refused. On save failure the in-memory changes are rolled back.
     */
    private void changeBaseCurrency(String newBase) {
        CurrencyManager cm = state.getCurrencyManager();
        String oldBase = cm.getBaseCurrency();
        if (newBase.equals(oldBase)) return;

        Map<String, Double> oldRates = new LinkedHashMap<>(cm.getExchangeRates());
        // Rates are "1 X = rate(X) old-base", so 1 old-base = 1/rate(newBase) new-base.
        Double newBaseRate = oldRates.get(newBase);
        boolean haveRate = newBaseRate != null && newBaseRate > 0
            && !newBaseRate.isNaN() && !newBaseRate.isInfinite();
        boolean needConversion = state.hasBaseCurrencyAmounts();
        java.util.Set<String> lacking = currenciesLackingRateAfterSwitch(state, newBase);
        if (!lacking.isEmpty()) {
            refreshCurrencyValue();
            showMsg("Can't switch the base currency to " + newBase + ": after the switch there would be no "
                + newBase + " exchange rate for " + String.join(", ", lacking)
                + ", so those amounts would be silently re-valued 1:1. "
                + "Add a " + newBase + " rate (1 " + newBase + " = ? " + oldBase + ")"
                + (lacking.size() > 1 || !lacking.contains(oldBase) ? " and rates for the other listed currencies" : "")
                + " first, then try again.", true);
            return;
        }
        double factor = haveRate ? 1.0 / newBaseRate : 1.0;
        if (needConversion) state.scaleBaseCurrencyAmounts(factor);

        List<Expense> stamped = state.getManager().stampMissingCurrency(oldBase);
        List<Debt> stampedDebts = new ArrayList<>();
        for (Debt d : state.getDebts()) {
            if (d.getCurrency() == null) { d.setCurrency(oldBase); stampedDebts.add(d); }
        }
        boolean ratesConverted = cm.changeBaseCurrency(newBase);

        try {
            if (!stamped.isEmpty()) state.saveExpenses();
            if (!stampedDebts.isEmpty()) state.getStorage().saveDebts(state.getDebts());
            if (needConversion) {
                state.getStorage().saveIncomes(state.getIncomes());
                state.getStorage().saveRecurringIncome(state.getRecurringIncome());
                state.getStorage().saveBudgets(state.getBudgets());
                state.getStorage().saveGoals(new ArrayList<>(state.getSavingsGoals()));
                state.getStorage().saveGoalContributions(new ArrayList<>(state.getGoalContributions()));
            }
            // Rates first, then base: if the base write fails, the BASE= line in the rates
            // file lets the loader convert them back to the still-configured old base.
            state.getStorage().saveExchangeRates(newBase, cm.getExchangeRates());
            state.getStorage().saveBaseCurrency(newBase);
        } catch (Exception ex) {
            // Stamped records already written to disk are harmless (explicit old-base code
            // means the same thing as "base" did), so only memory needs rolling back.
            for (Expense e : stamped) e.setCurrency(null);
            for (Debt d : stampedDebts) d.setCurrency(null);
            if (needConversion) {
                state.scaleBaseCurrencyAmounts(1.0 / factor);
                // Best effort: put the old-base amounts back on disk too.
                try {
                    state.getStorage().saveIncomes(state.getIncomes());
                    state.getStorage().saveRecurringIncome(state.getRecurringIncome());
                    state.getStorage().saveBudgets(state.getBudgets());
                    state.getStorage().saveGoals(new ArrayList<>(state.getSavingsGoals()));
                    state.getStorage().saveGoalContributions(new ArrayList<>(state.getGoalContributions()));
                } catch (Exception ignored) {
                    // the original error is reported below
                }
            }
            cm.setBaseCurrency(oldBase);
            cm.setExchangeRates(oldRates);
            refreshCurrencyValue();
            showMsg("Failed to change base currency: " + ex.getMessage(), true);
            return;
        }

        state.setCurrencySymbol(CurrencyManager.getSymbol(newBase));
        state.requestRefresh();
        if (!ratesConverted && !oldRates.isEmpty()) {
            showMsg("Base currency is now " + newBase + ". Your exchange rates were relative to " + oldBase
                + " and there was no " + newBase + " rate to convert them, so they were cleared — please re-enter them.", true);
        } else {
            showMsg("Base currency changed to " + newBase
                + (stamped.isEmpty() ? "" : "; existing entries keep their " + oldBase + " amounts")
                + (needConversion ? "; incomes, budgets and goals were converted at 1 " + oldBase + " = "
                    + String.format(java.util.Locale.ROOT, "%.4f", factor) + " " + newBase : ""), false);
        }
    }

    /**
     * Currencies in use that would have no rate to {@code newBase} after a base switch
     * (sorted; empty = the switch is safe). "In use" means every currency stamped on an
     * expense, recurring template or debt, plus the current base itself whenever any data
     * exists (unstamped records get stamped with it, and base-denominated settings are
     * converted from it). Without a rate, toBase would fall back to 1.0 and re-value them.
     */
    static java.util.Set<String> currenciesLackingRateAfterSwitch(SharedState state, String newBase) {
        CurrencyManager cm = state.getCurrencyManager();
        String oldBase = cm.getBaseCurrency();
        java.util.Set<String> used = new java.util.TreeSet<>();
        boolean anyData = state.hasBaseCurrencyAmounts();
        List<Expense> records = new ArrayList<>();
        if (state.getManager() != null) {
            records.addAll(state.getManager().getExpenses());
            records.addAll(state.getManager().getBaseRecurringExpenses());
        }
        for (Expense e : records) {
            if (e == null) continue;
            anyData = true;
            used.add(e.getCurrency() != null ? e.getCurrency() : oldBase);
        }
        for (Debt d : state.getDebts()) {
            anyData = true;
            used.add(d.getCurrency() != null ? d.getCurrency() : oldBase);
        }
        if (anyData) used.add(oldBase);
        return currenciesLackingRate(cm.getExchangeRates(), oldBase, newBase, used);
    }

    /** Pure core of {@link #currenciesLackingRateAfterSwitch}: which of {@code used} lack a rate to newBase. */
    static java.util.Set<String> currenciesLackingRate(Map<String, Double> oldRates, String oldBase,
                                                       String newBase, java.util.Collection<String> used) {
        java.util.Set<String> lacking = new java.util.TreeSet<>();
        if (newBase == null || newBase.equals(oldBase)) return lacking;
        Map<String, Double> converted = CurrencyManager.convertRates(oldRates, oldBase, newBase);
        for (String c : used) {
            if (c == null || c.equals(newBase)) continue;
            Double r = converted != null ? converted.get(c) : null;
            if (r == null || r <= 0 || r.isNaN() || r.isInfinite()) lacking.add(c);
        }
        return lacking;
    }

    private void refreshCurrencyValue() {
        suppressCurrencyListener = true;
        currencyCombo.setValue(state.getCurrencyManager().getBaseCurrency());
        suppressCurrencyListener = false;
    }

    // ======================== CATEGORIES ========================

    private void setupCategories() {
        categoryTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        catNameColumn.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().name()));
        catCountColumn.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().usageText()));
        categoryTable.setItems(categoryStats);

        categoryTable.setPlaceholder(Ui.emptyState("No categories yet", "They're created as you import and add transactions."));

        categoryTable.getSelectionModel().selectedItemProperty().addListener((obs, oldSel, newSel) -> {
            // The app sorts imports into these itself; without them transfers and income would be miscounted.
            boolean selected = newSel != null && !BUILT_IN.contains(newSel.name());
            renameCategoryButton.setDisable(!selected);
            deleteCategoryButton.setDisable(!selected);
        });

        refreshCategoryStats();
    }

    private void refreshCategoryStats() {
        Map<String, Long> counts = state.getManager().getExpenses().stream()
            .filter(e -> e.getCategory() != null)
            .collect(Collectors.groupingBy(Expense::getCategory, Collectors.counting()));
        List<CategoryStat> rows = new ArrayList<>();
        for (String c : state.getSortedCategories()) {
            rows.add(new CategoryStat(c, counts.getOrDefault(c, 0L)));
        }
        categoryStats.setAll(rows);
    }

    @FXML
    private void handleAddCategory() {
        TextField name = new TextField();
        new FormDialog(state.getStage(), "Add category", "Add")
            .add(FormDialog.field("Name", name))
            .onSubmit(() -> {
                String category = name.getText().trim();
                String problem = nameProblem(category);
                if (problem != null) return problem;
                state.getCategories().add(category);
                try {
                    state.getStorage().saveCategories(state.getCategories());
                } catch (Exception ex) {
                    state.getCategories().remove(category);
                    return "Couldn't save: " + ex.getMessage();
                }
                refreshCategoryStats();
                Toast.show("Added " + category);
                return null;
            })
            .show(name);
    }

    private String nameProblem(String category) {
        if (category.isEmpty()) return "Type a name.";
        if (category.length() > ExpenseManager.MAX_CATEGORY_LENGTH) {
            return "Use at most " + ExpenseManager.MAX_CATEGORY_LENGTH + " characters.";
        }
        return state.getCategories().contains(category) ? "You already have a category called " + category + "." : null;
    }

    @FXML
    private void handleRenameCategory() {
        CategoryStat selected = categoryTable.getSelectionModel().getSelectedItem();
        if (selected == null) return;
        String oldName = selected.name();
        TextField name = new TextField(oldName);
        new FormDialog(state.getStage(), "Rename " + oldName, "Rename")
            .add(FormDialog.field("Name", name))
            .onSubmit(() -> {
                String newName = name.getText().trim();
                if (newName.equals(oldName)) return null;
                String problem = nameProblem(newName);
                if (problem != null) {
                    return state.getCategories().contains(newName) ? problem + " To combine them, delete " + oldName
                        + " and move its transactions there." : problem;
                }
                problem = reassign(oldName, newName, () -> {
                    ObservableList<String> categories = state.getCategories();
                    int i = categories.indexOf(oldName);
                    if (i >= 0) categories.set(i, newName); else categories.add(newName);
                });
                if (problem == null) Toast.show("Renamed to " + newName);
                return problem;
            })
            .show(name);
    }

    @FXML
    private void handleDeleteCategory() {
        CategoryStat selected = categoryTable.getSelectionModel().getSelectedItem();
        if (selected == null) return;
        String category = selected.name();
        FormDialog form = new FormDialog(state.getStage(), "Delete " + category + "?", "Delete");
        List<String> others = state.getSortedCategories().stream().filter(c -> !c.equals(category)).toList();
        if (!isInUse(category)) {
            form.note("Nothing uses this category.").onSubmit(() -> {
                String problem = reassign(category, null, () -> state.getCategories().remove(category));
                if (problem == null) Toast.show("Deleted " + category);
                return problem;
            }).show(null);
            return;
        }
        ComboBox<String> target = new ComboBox<>(FXCollections.observableArrayList(others));
        target.setValue(others.contains(TransactionClassifier.UNCATEGORIZED) ? TransactionClassifier.UNCATEGORIZED
            : others.isEmpty() ? null : others.get(0));
        form.note("Everything in it moves to the category you choose.")
            .add(FormDialog.field("Move them to", target))
            .onSubmit(() -> {
                String to = target.getValue();
                if (to == null) return "Add another category first to move them to.";
                String problem = reassign(category, to, () -> state.getCategories().remove(category));
                if (problem == null) Toast.show("Moved everything in " + category + " to " + to);
                return problem;
            }).show(target);
    }

    private boolean isInUse(String category) {
        ExpenseManager manager = state.getManager();
        return java.util.stream.Stream.concat(manager.getExpenses().stream(), manager.getBaseRecurringExpenses().stream())
                .anyMatch(e -> category.equals(e.getCategory()))
            || state.getCategorizationRules().getRules().containsValue(category)
            || state.getBudgets().getOrDefault(category, 0.0) > 0;
    }

    @FXML
    private void handleExchangeRates() { ExchangeRatesDialog.open(state); }

    /**
     * Moves everything from one category to another, applies the change to the category list, and
     * saves. If saving fails everything in memory goes back to how it was.
     *
     * @param to null when nothing uses {@code from}
     * @return what went wrong, or null
     */
    private String reassign(String from, String to, Runnable updateCategoryList) {
        Map<Expense, String> categoryOf = state.getManager().snapshotCategories();
        List<String> categories = new ArrayList<>(state.getCategories());
        Map<String, Double> budgets = new HashMap<>(state.getBudgets());
        Map<String, String> rules = new LinkedHashMap<>(state.getCategorizationRules().getRules());

        if (to != null) cascadeReassign(from, to);
        else state.getBudgets().remove(from);
        updateCategoryList.run();
        try {
            state.saveExpenses();
            // Renaming also rewrites the categories of changed occurrences.
            state.saveRecurringOverrides();
            state.getStorage().saveBudgets(state.getBudgets());
            state.getStorage().saveCategorizationRules(state.getCategorizationRules().getRules());
            state.getStorage().saveCategories(state.getCategories());
        } catch (Exception ex) {
            state.getManager().restoreCategories(categoryOf);
            state.getCategories().setAll(categories);
            state.getBudgets().clear();
            state.getBudgets().putAll(budgets);
            state.getCategorizationRules().loadFrom(rules);
            return "Couldn't save: " + ex.getMessage();
        }
        state.requestRefresh();
        return null;
    }

    /** Reassigns expenses, recurring templates, budgets, and rules from {@code oldCat} to {@code newCat}. */
    private void cascadeReassign(String oldCat, String newCat) {
        state.getManager().renameCategory(oldCat, newCat);

        Map<String, Double> budgets = state.getBudgets();
        if (budgets.containsKey(oldCat)) {
            double v = budgets.remove(oldCat);
            budgets.merge(newCat, v, Double::sum);
        }

        Map<String, String> rules = state.getCategorizationRules().getRules();
        boolean ruleChanged = false;
        Map<String, String> updated = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : rules.entrySet()) {
            if (oldCat.equals(e.getValue())) { updated.put(e.getKey(), newCat); ruleChanged = true; }
            else updated.put(e.getKey(), e.getValue());
        }
        if (ruleChanged) state.getCategorizationRules().loadFrom(updated);
    }

    private void showMsg(String message, boolean isError) {
        UIUtils.showMessage(message, isError, messageLabel);
    }

    /** A category and how many transactions use it. */
    public record CategoryStat(String name, long count) {
        public String usageText() {
            if (count == 0) return "—";
            return count + (count == 1 ? " transaction" : " transactions");
        }
    }
}
