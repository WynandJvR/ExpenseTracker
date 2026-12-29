package com.wyn.expensetracker;

import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.collections.transformation.SortedList;
import javafx.fxml.FXML;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.stage.FileChooser;
import javafx.util.Duration;

import java.io.File;
import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** The Transactions screen: find, select, recategorise, edit and export transactions. */
public class ExpensesController {

    @FXML private Label viewSummaryLabel;
    @FXML private TextField searchField;
    @FXML private Label viewTotalLabel;
    @FXML private ComboBox<String> filterKindCombo;
    @FXML private ComboBox<String> filterCategoryCombo;
    @FXML private ComboBox<String> filterTagCombo;
    @FXML private TextField filterMinAmount;
    @FXML private TextField filterMaxAmount;
    @FXML private Button filterToggleButton;
    @FXML private Button clearFiltersButton;
    @FXML private HBox filterFieldsBox;

    @FXML private TableView<Expense> expenseTable;
    @FXML private TableColumn<Expense, LocalDate> dateColumn;
    @FXML private TableColumn<Expense, String> descriptionColumn;
    @FXML private TableColumn<Expense, String> expenseCategoryColumn;
    @FXML private TableColumn<Expense, Double> amountColumn;
    @FXML private TableColumn<Expense, String> tagsColumn;
    @FXML private TableColumn<Expense, String> receiptColumn;

    @FXML private ToggleButton groupToggle;
    @FXML private ListView<Shop> shopList;

    @FXML private HBox selectionBar;
    @FXML private Label selectionLabel;
    @FXML private Button editButton;
    @FXML private Button categoryButton;
    @FXML private MenuButton typeButton;
    @FXML private Label expenseErrorLabel;

    private static final String KIND_ALL = "All types";
    private static final String ALL_CATEGORIES = "All categories";
    private static final String ALL_TAGS = "All tags";
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    private SharedState state;
    private LoanMenu loanMenu;
    private TransactionActions actions;
    private boolean suppressFilterListener = false;
    private boolean initialized = false;

    public void init(SharedState state, TransactionActions actions) {
        this.state = state;
        this.actions = actions;
        loanMenu = new LoanMenu(state);
        if (initialized) return;
        initialized = true;
        setupTable();
        setupShops();
        setupSelection();
        setupFilters();
    }

    // ======================== TABLE ========================

    private void setupTable() {
        expenseTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        SortedList<Expense> sorted = new SortedList<>(state.getFilteredData());
        sorted.comparatorProperty().bind(expenseTable.comparatorProperty());
        expenseTable.setItems(sorted);
        sortBy(dateColumn, TableColumn.SortType.DESCENDING);

        expenseTable.setRowFactory(tv -> {
            TableRow<Expense> row = new TableRow<>() {
                @Override
                protected void updateItem(Expense item, boolean empty) {
                    super.updateItem(item, empty);
                    getStyleClass().removeAll("excluded-row", "income-row", "refund-row");
                    if (empty || item == null) return;
                    switch (TransactionType.of(item)) {
                        case NOT_COUNTED -> getStyleClass().add("excluded-row");
                        case INCOME -> getStyleClass().add("income-row");
                        case REFUND -> getStyleClass().add("refund-row");
                        default -> { }
                    }
                }
            };
            row.setOnMouseClicked(e -> {
                if (e.getClickCount() == 2 && !row.isEmpty()) edit(row.getItem());
            });
            return row;
        });

        dateColumn.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(LocalDate item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.format(DATE_FORMAT));
            }
        });
        descriptionColumn.setCellValueFactory(c -> new SimpleStringProperty(state.shownName(c.getValue())));
        descriptionColumn.setCellFactory(col -> new TableCell<>() {
            {
                // The bank's full text, when the column cuts it off or shows the user's own name for it.
                HoverTip.install(this, () -> {
                    Expense e = isEmpty() || getTableRow() == null ? null : getTableRow().getItem();
                    String bank = e == null ? null : e.getDescription();
                    return bank != null && (bank.length() > 30 || !bank.equals(getItem())) ? bank : null;
                });
            }

            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty ? null : item);
            }
        });
        expenseCategoryColumn.setCellFactory(col -> new CategoryCell());
        amountColumn.setCellFactory(col -> new TableCell<>() {
            {
                HoverTip.install(this, () -> getTableRow() == null || getTableRow().getItem() == null ? null
                    : conversionText(getTableRow().getItem()));
            }

            @Override
            protected void updateItem(Double item, boolean empty) {
                super.updateItem(item, empty);
                Expense e = empty || getTableRow() == null ? null : getTableRow().getItem();
                setText(e == null ? null : amountText(e));
            }
        });
        tagsColumn.setCellValueFactory(c -> new SimpleStringProperty(String.join(", ", c.getValue().getTags())));
        tagsColumn.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null || item.isEmpty()) {
                    setGraphic(null);
                    return;
                }
                HBox chips = new HBox(4);
                chips.setAlignment(Pos.CENTER_LEFT);
                for (String tag : item.split(", ")) chips.getChildren().add(Ui.label(tag, "tag-badge"));
                setGraphic(chips);
            }
        });
        receiptColumn.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null || item.isEmpty()) {
                    setGraphic(null);
                    return;
                }
                Button open = Ui.button("", "receipt-button", () -> viewReceipt(getTableRow().getItem()));
                open.setAccessibleText("View receipt");
                HoverTip.install(open, "View receipt");
                setGraphic(open);
            }
        });
    }

    /** The category as a button: click it to choose another. */
    private final class CategoryCell extends TableCell<Expense, String> {
        private final Button pill = Ui.button("", "category-pill", this::pick);

        private void pick() {
            Expense e = getTableRow().getItem();
            if (e == null) return;
            if (isOccurrence(e)) {
                edit(e);
                return;
            }
            if (e.getDebtId() != null) {
                ContextMenu menu = new ContextMenu();
                menu.getItems().setAll(loanMenu.items(List.of(e)));
                menu.show(pill, javafx.geometry.Side.BOTTOM, 0, 4);
                return;
            }
            // Part of a bigger selection: change them all, as the highlighted rows suggest.
            List<Expense> selected = selected();
            pickCategory(pill, selected.contains(e) ? selected : List.of(e));
        }

        @Override
        protected void updateItem(String item, boolean empty) {
            super.updateItem(item, empty);
            if (empty || item == null) {
                setGraphic(null);
                return;
            }
            boolean missing = TransactionClassifier.UNCATEGORIZED.equals(item);
            Expense e = getTableRow() == null ? null : getTableRow().getItem();
            String loan = e == null ? null : loanText(e);
            missing &= loan == null;
            pill.setText(loan != null ? loan : missing ? "Choose category" : item);
            pill.getStyleClass().remove("category-missing");
            if (missing) pill.getStyleClass().add("category-missing");
            setGraphic(pill);
        }
    }

    /** "Borrowed · Car" or "Pays back · Car"; null when it isn't part of a loan. */
    private String loanText(Expense e) {
        if (e.getDebtId() == null) return null;
        Debt loan = Loans.byId(state, e.getDebtId());
        return (Loans.cameIn(e) ? "Borrowed" : "Pays back") + (loan == null ? " a loan" : " · " + loan.getName());
    }

    private String amountText(Expense e) {
        String base = state.getCurrencyManager().getBaseCurrency();
        String text = e.getCurrency() != null && !e.getCurrency().equals(base)
            ? CurrencyManager.fmt(e.getAmount(), e.getCurrency()) : fmt(e.getAmount());
        return (e.isIncome() || e.isRefund() ? "+" : "") + text;
    }

    /** What a foreign amount is worth in the base currency, or null for a normal one. */
    private String conversionText(Expense e) {
        CurrencyManager cm = state.getCurrencyManager();
        if (e.getCurrency() == null || e.getCurrency().equals(cm.getBaseCurrency())) return null;
        return cm.hasRate(e.getCurrency()) ? "= " + fmt(cm.toBase(e.getAmount(), e.getCurrency()))
            : "No exchange rate set for " + e.getCurrency() + ", so it's counted 1:1";
    }

    private void sortBy(TableColumn<Expense, ?> column, TableColumn.SortType type) {
        column.setSortType(type);
        expenseTable.getSortOrder().setAll(List.of(column));
    }

    // ======================== GROUPED BY SHOP ========================

    private void setupShops() {
        shopList.setCellFactory(list -> new ShopCell(state, this::pickCategory, shop -> rename(shop.latest()),
            shop -> DrillDownDialog.show(state, state.title(shop.latest()), shop.rows())));
        // Arrow keys and Enter are enough to work through the whole list.
        shopList.setOnKeyPressed(e -> {
            Shop shop = shopList.getSelectionModel().getSelectedItem();
            if (e.getCode() != KeyCode.ENTER || shop == null || shop.editable().isEmpty()) return;
            pickCategory(shop, shopList);
            e.consume();
        });
        groupToggle.selectedProperty().addListener((obs, was, now) -> {
            handleClearSelection();
            Ui.show(shopList, now);
            Ui.show(expenseTable, !now);
            filterChanged();
        });
    }

    private void pickCategory(Shop shop, Node below) {
        int index = shopList.getItems().indexOf(shop);
        pickCategory(below, shop.editable());
        shopList.getSelectionModel().select(index);
    }

    /** Refills the grouped list, staying at the same place so the next shop is the next Enter. */
    private void updateShops() {
        if (!groupToggle.isSelected()) return;
        int index = shopList.getSelectionModel().getSelectedIndex();
        shopList.getItems().setAll(Shop.group(state.getFilteredData()));
        if (index < 0 || shopList.getItems().isEmpty()) return;
        shopList.getSelectionModel().select(Math.min(index, shopList.getItems().size() - 1));
    }

    private void rename(Expense e) {
        TextField name = new TextField(state.shownName(e));
        String key = PayeeNames.key(e.getDescription());
        long same = state.getExpenseList().stream().filter(x -> key.equals(PayeeNames.key(x.getDescription()))).count();
        new FormDialog(state.getStage(), "Rename", "Save")
            .note((same == 1 ? "Shown on this transaction" : "Shown on all " + same + " of these transactions")
                + " and on future ones. Leave it empty to go back to the usual name.")
            .add(FormDialog.field("Name", name), Ui.wrapped("Bank's text: " + e.getDescription(), "faint-text"))
            .onSubmit(() -> {
                // Saving it unchanged isn't a name.
                String typed = name.getText().trim();
                TransactionActions.Result r = actions.rename(e, typed.equals(e.getDescription().trim()) || typed.equals(SharedState.usualName(e)) ? "" : typed);
                if (r.ok()) report(r, typed.isEmpty() ? "Showing the usual name again" : "Renamed to " + typed);
                return r.error();
            })
            .show(name);
    }

    /** What the Description column says for this transaction. */
    String shownName(Expense e) { return state.shownName(e); }

    // ======================== SELECTION ========================

    private void setupSelection() {
        expenseTable.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        expenseTable.getSelectionModel().getSelectedItems().addListener(
            (javafx.collections.ListChangeListener<Expense>) c -> updateSelectionBar());
        typeButton.getItems().add(new MenuItem()); // rebuilt for the selection; without one it wouldn't open
        typeButton.setOnShowing(e -> {
            typeButton.getItems().clear();
            for (TransactionType t : TransactionType.values()) typeButton.getItems().add(typeItem(t));
            List<MenuItem> loan = loanMenu.items(selected());
            if (!loan.isEmpty()) typeButton.getItems().add(new SeparatorMenuItem());
            typeButton.getItems().addAll(loan);
        });
        expenseTable.setOnKeyPressed(e -> {
            if (selected().isEmpty()) return;
            if (Shortcuts.isDelete(e)) handleDelete();
            else if (e.getCode() == KeyCode.ENTER) handleEdit();
            else if (e.getCode() == KeyCode.ESCAPE) handleClearSelection();
            else if (e.isShortcutDown() && e.getCode() == KeyCode.C) copySelected();
            else return;
            e.consume();
        });
        ContextMenu menu = new ContextMenu();
        // Rebuilt for whatever is selected. It needs one item up front or it would never open.
        menu.getItems().add(new MenuItem());
        menu.setOnShowing(e -> buildContextMenu(menu));
        expenseTable.setContextMenu(menu);
        updateSelectionBar();
    }

    private List<Expense> selected() {
        return expenseTable.getSelectionModel().getSelectedItems().stream().filter(Objects::nonNull).toList();
    }

    private static boolean isOccurrence(Expense e) { return e.getRecurringId() != null; }

    private void updateSelectionBar() {
        List<Expense> rows = selected();
        Ui.show(selectionBar, !rows.isEmpty());
        if (rows.isEmpty()) return;
        double total = rows.stream().mapToDouble(state::toBase).sum();
        selectionLabel.setText(rows.size() == 1 ? "1 selected" : rows.size() + " selected · " + fmt(total));
        editButton.setDisable(rows.size() != 1);
        boolean onlyOccurrences = rows.stream().allMatch(ExpensesController::isOccurrence);
        categoryButton.setDisable(onlyOccurrences);
        typeButton.setDisable(onlyOccurrences);
    }

    private MenuItem typeItem(TransactionType type) {
        return item(type.toString(), () -> {
            List<Expense> rows = selected();
            report(actions.setType(rows, type), count(rows.size()) + " now " + (rows.size() == 1 ? "counts" : "count")
                + " as " + type.toString().toLowerCase(Locale.ENGLISH));
        });
    }

    private static MenuItem item(String text, Runnable action) {
        MenuItem item = new MenuItem(text);
        item.setOnAction(e -> action.run());
        return item;
    }

    private void buildContextMenu(ContextMenu menu) {
        List<Expense> rows = selected();
        menu.getItems().clear();
        if (rows.isEmpty()) {
            menu.getItems().add(item("Add transaction…", () -> TransactionDialog.add(state, actions)));
            return;
        }
        boolean occurrences = rows.stream().anyMatch(ExpensesController::isOccurrence);
        Expense only = rows.size() == 1 ? rows.get(0) : null;
        if (only != null) menu.getItems().add(item("Edit…", this::handleEdit));
        if (only != null && occurrences) {
            menu.getItems().add(item("Skip this date", this::handleDelete));
            if (state.getManager().hasOverride(only)) {
                menu.getItems().add(item("Undo changes to this date", () -> resetOccurrence(only)));
            }
        }
        if (!occurrences) {
            Menu type = new Menu("Count as");
            for (TransactionType t : TransactionType.values()) type.getItems().add(typeItem(t));
            menu.getItems().addAll(item("Change category…", this::handleChangeCategory), type);
            menu.getItems().addAll(loanMenu.items(rows));
            menu.getItems().addAll(                item("Tags…", () -> editTags(rows)));
        }
        if (only != null && !PayeeNames.key(only.getDescription()).isEmpty()) {
            menu.getItems().add(item("Rename everywhere…", () -> rename(only)));
        }
        if (only != null && !occurrences) {
            boolean hasReceipt = TransactionActions.hasOwnReceipt(only);
            Menu receipt = new Menu("Receipt");
            if (hasReceipt) receipt.getItems().add(item("View", () -> viewReceipt(only)));
            receipt.getItems().add(item(hasReceipt ? "Replace…" : "Attach…", () -> attachReceipt(only)));
            if (hasReceipt) receipt.getItems().add(item("Remove", () -> removeReceipt(only)));
            menu.getItems().addAll(receipt, new SeparatorMenuItem(),
                item("Repeats regularly…", () -> RecurringDialog.repeat(state, only)));
            if (!only.isExcluded() && TransactionActions.learnableKeyword(only) != null) {
                menu.getItems().add(item("This is one of my own accounts", () -> markAsOwnAccount(only)));
            }
        }
        menu.getItems().addAll(new SeparatorMenuItem(), item("Copy", this::copySelected));
        if (!occurrences) menu.getItems().add(item("Delete", this::handleDelete));
    }

    // ======================== ACTIONS ========================

    /** Shows how an action went: an inline error, or a confirmation with Undo. */
    private void report(TransactionActions.Result result, String success) {
        if (result.ok()) {
            showMsg("", false);
            if (result.changed()) state.confirmWithUndo(success); else Toast.show("Nothing to change");
        } else {
            showMsg(result.error(), true);
        }
    }

    private static String count(int n) { return n + " transaction" + (n == 1 ? "" : "s"); }

    private void edit(Expense e) {
        if (isOccurrence(e)) RecurringDialog.editOccurrence(state, e);
        else TransactionDialog.edit(state, actions, e);
    }

    @FXML
    private void handleEdit() {
        if (selected().size() == 1) edit(selected().get(0));
    }

    @FXML
    private void handleChangeCategory() {
        pickCategory(categoryButton.isVisible() ? categoryButton : expenseTable, selected());
    }

    private void pickCategory(Node below, List<Expense> rows) {
        String current = rows.size() == 1 ? rows.get(0).getCategory() : null;
        CategoryPicker.show(below, state.getSortedCategories(), current, category -> {
            TransactionActions.Result r = actions.setCategory(rows, category);
            report(r, "Moved " + count(rows.size()) + " to " + category
                + (r.alsoMoved() > 0 ? ", and " + r.alsoMoved() + " similar" : r.alsoMoved() == 0 ? ". Future imports will follow" : ""));
            if (groupToggle.isSelected()) shopList.requestFocus();
        });
    }

    @FXML
    private void handleDelete() {
        List<Expense> rows = selected();
        if (rows.isEmpty()) return;
        // Everything else can be undone; a receipt file can't.
        long receipts = rows.stream().filter(TransactionActions::hasOwnReceipt).count();
        if (receipts > 0 && !UIUtils.confirm(state.getStage(), "Delete " + count(rows.size()) + "?",
            receipts == 1 ? "The attached receipt is deleted too, and can't be brought back with Undo."
                : receipts + " attached receipts are deleted too, and can't be brought back with Undo.", "Delete")) return;
        boolean skipped = rows.stream().allMatch(ExpensesController::isOccurrence);
        List<String> loans = new Loans(state).endedWithout(rows).stream().filter(Debt::isFromTransactions).map(Debt::getName).toList();
        report(actions.delete(rows), skipped ? "Skipped. The rest of the series is kept" : "Deleted " + count(rows.size())
            + (loans.isEmpty() ? "" : ", and " + String.join(", ", loans) + " from Debts"));
    }

    @FXML
    private void handleClearSelection() { expenseTable.getSelectionModel().clearSelection(); }

    private void markAsOwnAccount(Expense item) {
        TransactionActions.Result r = actions.markAsOwnAccount(item);
        report(r, count(r.alsoMoved()) + " now " + (r.alsoMoved() == 1 ? "counts" : "count")
            + " as transfers between your accounts");
    }

    private void editTags(List<Expense> rows) {
        // Several rows: show the tags they share, and leave the ones only some have alone.
        Set<String> shared = rows.get(0).getTags();
        for (Expense e : rows) shared.retainAll(e.getTags());
        TagDialog.open(state.getStage(), shared, state.getTags(), chosen -> {
            Set<String> added = new LinkedHashSet<>(chosen), removed = new LinkedHashSet<>(shared);
            added.removeAll(shared);
            removed.removeAll(chosen);
            if (added.isEmpty() && removed.isEmpty()) return null;
            TransactionActions.Result r = actions.changeTags(rows, added, removed);
            if (r.ok()) state.confirmWithUndo("Tags saved");
            return r.error();
        });
    }

    private void copySelected() {
        UIUtils.copyToClipboard(String.join("\n", selected().stream()
            .map(e -> UIUtils.clipboardText(e, state.getCurrencySymbol())).toList()));
        Toast.show("Copied");
    }

    private void resetOccurrence(Expense occurrence) {
        try {
            state.getManager().resetOccurrence(occurrence);
            state.saveRecurringOverrides();
        } catch (Exception ex) {
            showMsg("Failed to reset occurrence: " + ex.getMessage(), true);
            return;
        }
        state.syncExpenseList();
        state.requestRefresh();
        showMsg("Occurrence restored to series default", false);
    }

    // ======================== FILTERS ========================

    private void setupFilters() {
        PauseTransition searchDebounce = new PauseTransition(Duration.millis(200));
        searchDebounce.setOnFinished(e -> updateFiltering());
        searchField.textProperty().addListener((obs, was, now) -> searchDebounce.playFromStart());

        filterKindCombo.getItems().add(KIND_ALL);
        for (TransactionType t : TransactionType.values()) filterKindCombo.getItems().add(t.toString());
        filterKindCombo.setValue(KIND_ALL);
        filterKindCombo.valueProperty().addListener((obs, was, now) -> filterChanged());
        filterCategoryCombo.valueProperty().addListener((obs, was, now) -> filterChanged());
        filterTagCombo.valueProperty().addListener((obs, was, now) -> filterChanged());
        filterMinAmount.textProperty().addListener((obs, was, now) -> filterChanged());
        filterMaxAmount.textProperty().addListener((obs, was, now) -> filterChanged());
    }

    private void filterChanged() {
        if (!suppressFilterListener) updateFiltering();
    }

    /** Changes several filters but filters the table once. */
    private void setFilters(Runnable changes) {
        suppressFilterListener = true;
        try {
            changes.run();
        } finally {
            suppressFilterListener = false;
        }
        updateFiltering();
    }

    public void refresh() {
        // Only show the tag and receipt columns once they carry information.
        boolean tagged = false, receipts = false;
        for (Expense e : state.getExpenseList()) {
            tagged |= !e.getTags().isEmpty();
            receipts |= e.getReceiptPath() != null && !e.getReceiptPath().isEmpty();
            if (tagged && receipts) break;
        }
        tagsColumn.setVisible(tagged);
        receiptColumn.setVisible(receipts);
        setFilters(() -> {
            fillChoices(filterCategoryCombo, ALL_CATEGORIES, state.getSortedCategories());
            fillChoices(filterTagCombo, ALL_TAGS, state.getTags().stream().sorted(SharedState.CATEGORY_ORDER).toList());
        });
        expenseTable.refresh(); // rows can change in place (type, tags), which the list doesn't announce
        updateSelectionBar();
    }

    /** Refills a filter, keeping what was chosen if it still exists. */
    private static void fillChoices(ComboBox<String> combo, String all, List<String> choices) {
        String was = combo.getValue();
        List<String> items = new ArrayList<>(List.of(all));
        items.addAll(choices);
        if (!combo.getItems().equals(items)) combo.getItems().setAll(items);
        combo.setValue(was != null && items.contains(was) ? was : all);
    }

    private void updateFiltering() {
        Period period = state.getPeriod();
        Set<String> paid = state.getRecurringCoverage().coveredRecurringIds;
        String typed = searchField.getText() == null ? "" : searchField.getText().trim().toLowerCase(Locale.ROOT);
        String kind = chosen(filterKindCombo, KIND_ALL);
        String category = chosen(filterCategoryCombo, ALL_CATEGORIES);
        String tag = chosen(filterTagCombo, ALL_TAGS);
        Double min = UIUtils.parseAmount(filterMinAmount.getText());
        Double max = UIUtils.parseAmount(filterMaxAmount.getText());

        state.getFilteredData().setPredicate(e ->
            period.contains(e.getDate())
                // A planned bill that's on the statement too is one payment, so it's listed once.
                && (e.getRecurringId() == null || !paid.contains(e.getRecurringId()))
                && (kind == null || ofKind(e, kind))
                && (category == null || category.equals(e.getCategory()))
                && (tag == null || e.hasTag(tag))
                && (min == null || e.getAmount() >= min)
                && (max == null || e.getAmount() <= max)
                && (typed.isEmpty() || matches(e, typed)));

        boolean filtered = !typed.isEmpty() || kind != null || category != null || tag != null || min != null || max != null;
        Ui.show(clearFiltersButton, filtered);
        updateSummary(period);
        updateShops();
        // A node can only be in one place, so each list gets its own.
        expenseTable.setPlaceholder(emptyState(filtered, period));
        shopList.setPlaceholder(emptyState(filtered, period));
    }

    private static String chosen(ComboBox<String> combo, String all) {
        return combo.getValue() == null || all.equals(combo.getValue()) ? null : combo.getValue();
    }

    /** "Spending" means what the Overview counts, so a bill already covered by an import isn't listed twice. */
    private boolean ofKind(Expense e, String kind) {
        return TransactionType.of(e).toString().equals(kind)
            && (!kind.equals(TransactionType.SPENDING.toString()) || state.countsAsSpend(e));
    }

    private boolean matches(Expense e, String typed) {
        return (e.getDescription() != null && e.getDescription().toLowerCase(Locale.ROOT).contains(typed))
            || state.shownName(e).toLowerCase(Locale.ROOT).contains(typed)
            || e.getCategory().toLowerCase(Locale.ROOT).contains(typed)
            || String.format(Locale.ROOT, "%.2f", e.getAmount()).contains(typed)
            || e.getDate().toString().contains(typed)
            || e.getTags().stream().anyMatch(t -> t.toLowerCase(Locale.ROOT).contains(typed));
    }

    private Node emptyState(boolean filtered, Period period) {
        if (state.getExpenseList().isEmpty()) {
            return Ui.emptyState("No transactions yet", "Import a bank statement, or add one by hand.",
                Ui.button("Add transaction", "accent-button", () -> TransactionDialog.add(state, actions)));
        }
        if (TransactionClassifier.UNCATEGORIZED.equals(filterCategoryCombo.getValue()) && noOtherFilters()) {
            return Ui.emptyState("Everything" + (period.isAll() ? "" : " in " + shown(period)) + " has a category", null,
                Ui.button("Show all transactions", "secondary-button", this::handleClearFilters));
        }
        if (filtered) {
            return Ui.emptyState("Nothing matches these filters", period.isAll() ? null : "Try a longer period, at the top.",
                Ui.button("Clear filters", "secondary-button", this::handleClearFilters));
        }
        return Ui.emptyState("No transactions in " + (period.isAll() ? "any month" : shown(period)), null,
            Ui.button("Show all time", "secondary-button", () -> state.setPeriod(Period.ALL)));
    }

    /** For the middle of a sentence: a month by name, anything else as "these dates". */
    private static String shown(Period period) { return period.month() != null ? period.toString() : "these dates"; }

    /** What's on screen: which dates, how many, and what they come to. */
    private void updateSummary(Period period) {
        List<Expense> listed = List.copyOf(state.getFilteredData());
        double in = listed.stream().filter(SharedState::isIncomeItem).mapToDouble(state::toBase).sum();
        double out = state.netSpend(listed); // as on the Overview
        List<String> totals = new ArrayList<>();
        if (in > 0.005) totals.add(fmt(in) + " in");
        if (out < -0.005) totals.add(fmt(-out) + " refunded"); // only refunds, or mostly
        else if (out > 0.005 || in <= 0.005) totals.add(fmt(out) + " out");
        viewSummaryLabel.setText(period + " · " + count(listed.size()));
        viewTotalLabel.setText(String.join(" · ", totals));
    }

    @FXML
    private void handleToggleFilters() {
        Ui.show(filterFieldsBox, !filterFieldsBox.isVisible());
        filterToggleButton.setText(filterFieldsBox.isVisible() ? "Fewer filters" : "More filters");
    }

    @FXML
    private void handleClearFilters() { setFilters(this::resetFilters); }

    /** Nothing is filtered on apart from the category and the dates. */
    private boolean noOtherFilters() {
        return searchField.getText().isBlank() && chosen(filterKindCombo, KIND_ALL) == null && chosen(filterTagCombo, ALL_TAGS) == null
            && filterMinAmount.getText().isBlank() && filterMaxAmount.getText().isBlank();
    }

    private void resetFilters() {
        searchField.clear();
        filterKindCombo.setValue(KIND_ALL);
        filterCategoryCombo.setValue(ALL_CATEGORIES);
        filterTagCombo.setValue(ALL_TAGS);
        filterMinAmount.clear();
        filterMaxAmount.clear();
    }

    // ======================== OPENED FROM OTHER SCREENS ========================

    /** Opens the uncategorised transactions, with one line per shop to sort. */
    public void showUncategorized() {
        showCategory(TransactionClassifier.UNCATEGORIZED);
        groupToggle.setSelected(true);
        shopList.getSelectionModel().selectFirst();
        Platform.runLater(shopList::requestFocus); // once the screen has changed
    }

    /** Opens the transactions in {@code category}, for the dates on show. */
    public void showCategory(String category) {
        groupToggle.setSelected(false);
        setFilters(() -> {
            resetFilters();
            if (!filterCategoryCombo.getItems().contains(category)) filterCategoryCombo.getItems().add(category);
            filterCategoryCombo.setValue(category);
        });
        // Group repeat merchants together so one change sorts the whole group.
        sortBy(descriptionColumn, TableColumn.SortType.ASCENDING);
    }

    /** Opens the income, spending, etc. of the dates on show. */
    public void showType(TransactionType type) {
        groupToggle.setSelected(false);
        setFilters(() -> {
            resetFilters();
            filterKindCombo.setValue(type.toString());
        });
        sortBy(dateColumn, TableColumn.SortType.DESCENDING);
    }

    public void focusSearch() {
        searchField.requestFocus();
        searchField.selectAll();
    }

    public ObservableList<Expense> getTableItems() { return expenseTable.getItems(); }

    /**
     * Captures the current sort as "columnKey\tSortType" (empty string if unsorted), for persistence.
     * Keys on a stable column identifier (fx:id, falling back to header text) so it survives column reordering.
     */
    public String getSortState() {
        if (expenseTable.getSortOrder().isEmpty()) return "";
        TableColumn<Expense, ?> col = expenseTable.getSortOrder().get(0);
        String key = columnKey(col);
        return key.isEmpty() ? "" : key + "\t" + col.getSortType();
    }

    /** Restores a sort previously captured by {@link #getSortState()}; ignores malformed/stale input. */
    public void applySortState(String state) {
        if (state == null || state.isBlank()) return;
        try {
            int sep = state.lastIndexOf('\t');
            if (sep < 0) return; // unrecognised (e.g. older index-based) format — keep default order
            String key = state.substring(0, sep);
            TableColumn.SortType type = TableColumn.SortType.valueOf(state.substring(sep + 1));
            for (TableColumn<Expense, ?> col : expenseTable.getColumns()) {
                if (key.equals(columnKey(col))) {
                    col.setSortType(type);
                    expenseTable.getSortOrder().setAll(col);
                    return;
                }
            }
        } catch (Exception ignored) { /* stale/invalid state — keep default order */ }
    }

    /** Stable identifier for a column: its fx:id if set, otherwise its header text. */
    private static String columnKey(TableColumn<Expense, ?> col) {
        if (col.getId() != null && !col.getId().isEmpty()) return col.getId();
        return col.getText() == null ? "" : col.getText();
    }

    // ======================== EXPORT ========================

    @FXML
    public void handleExport() { export(state.getManager().getExpensesForSave(), "expenses.xlsx"); }

    @FXML
    private void handleExportFiltered() {
        FilteredList<Expense> shown = state.getFilteredData();
        if (shown.isEmpty()) {
            showMsg("There's nothing in this view to export.", true);
            return;
        }
        export(new ArrayList<>(shown), "expenses " + state.getPeriod().toString().replace('–', '-') + ".xlsx");
    }

    private void export(List<Expense> rows, String suggestedName) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Export to Excel");
        chooser.setInitialDirectory(new File(System.getProperty("user.home")));
        chooser.setInitialFileName(suggestedName);
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Excel workbook", "*.xlsx"));
        File file = chooser.showSaveDialog(state.getStage());
        if (file == null) return;
        try {
            ExcelExporter.exportExpenses(rows, new ArrayList<>(state.getDebts()), new ArrayList<>(state.getDebtPayments()),
                file.getAbsolutePath());
            Toast.show("Exported " + count(rows.size()) + " to " + file.getName());
        } catch (IOException ex) {
            showMsg("Couldn't export: " + ex.getMessage(), true);
        }
    }

    // ======================== RECEIPTS ========================

    private void viewReceipt(Expense expense) {
        if (expense.getReceiptPath() == null) return;
        File file = actions.receiptFile(expense);
        if (!file.exists()) {
            showMsg("Receipt file not found: " + expense.getReceiptPath(), true);
            return;
        }
        try {
            ReceiptView.show(state, expense, file);
        } catch (IOException | RuntimeException ex) {
            showMsg("Couldn't read the receipt: " + ex.getMessage(), true);
        }
    }

    private void attachReceipt(Expense expense) {
        if (expense.getRecurringId() != null) {
            // Generated occurrences are rebuilt on refresh; the receipt link would be lost.
            showMsg("Receipts can't be attached to a single recurring occurrence", true);
            return;
        }
        FileChooser fileChooser = new FileChooser();
        fileChooser.setTitle("Attach Receipt Image");
        fileChooser.getExtensionFilters().addAll(
            new FileChooser.ExtensionFilter("Image Files", "*.jpg", "*.jpeg", "*.png", "*.bmp", "*.tiff", "*.gif"),
            new FileChooser.ExtensionFilter("All Files", "*.*")
        );
        java.io.File selected = fileChooser.showOpenDialog(state.getStage());
        if (selected == null) return;

        try {
            String receiptsDir = state.getStorage().getReceiptsDir();
            String ext = "";
            int dot = selected.getName().lastIndexOf('.');
            if (dot >= 0) ext = selected.getName().substring(dot);
            String destName = System.currentTimeMillis() + "_" + expense.getCategory().replaceAll("[^a-zA-Z0-9]", "") + ext;
            java.io.File dest = new java.io.File(receiptsDir, destName);
            java.nio.file.Files.copy(selected.toPath(), dest.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);

            expense.setReceiptPath(dest.getName());
            state.saveExpenses();
            state.requestRefresh();
            showMsg("Receipt attached", false);
        } catch (Exception ex) {
            showMsg("Error attaching receipt: " + ex.getMessage(), true);
        }
    }

    private void removeReceipt(Expense e) {
        String was = e.getReceiptPath();
        e.setReceiptPath(null);
        try {
            state.saveExpenses();
            if (state.getImportRegistry() != null) {
                state.getImportRegistry().receiptFileRemoved(was);
                state.getImportRegistry().save();
            }
            Toast.show("Receipt removed");
        } catch (IOException ex) {
            e.setReceiptPath(was);
            showMsg("Couldn't save: " + ex.getMessage(), true);
        }
        state.requestRefresh();
    }

    private String fmt(double amount) { return UIUtils.fmt(amount, state.getCurrencySymbol()); }

    private void showMsg(String message, boolean isError) {
        UIUtils.showMessage(message, isError, expenseErrorLabel);
    }
}
