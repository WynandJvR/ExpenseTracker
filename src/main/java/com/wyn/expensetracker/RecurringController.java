package com.wyn.expensetracker;

import javafx.fxml.FXML;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;

/** The Recurring screen: the bills and income the user tracks. */
public class RecurringController {

    @FXML private TableView<RecurringExpense> recurringTable;
    @FXML private TableColumn<RecurringExpense, String> recurringNameColumn;
    @FXML private TableColumn<RecurringExpense, Double> recurringAmountColumn;
    @FXML private TableColumn<RecurringExpense, RecurrenceType> recurringFrequencyColumn;
    @FXML private TableColumn<RecurringExpense, LocalDate> recurringStartColumn;
    @FXML private TableColumn<RecurringExpense, LocalDate> recurringEndColumn;
    @FXML private TableColumn<RecurringExpense, RecurringExpense> recurringMonthlyColumn;
    @FXML private VBox totalBox;
    @FXML private Label recurringErrorLabel;
    @FXML private VBox suggestionBox;
    @FXML private HBox rowButtons;
    @FXML private Button editRecurringButton;
    @FXML private Button deleteRecurringButton;

    private static final double ROW = 37, HEADER = 43;

    private SharedState state;
    private boolean initialized = false;

    private Runnable onOpenCheckup = () -> {};

    public void setOnOpenCheckup(Runnable open) { onOpenCheckup = open; }

    public void init(SharedState state) {
        this.state = state;
        if (initialized) return;
        initialized = true;

        recurringTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        recurringTable.setItems(state.getRecurringList());
        recurringTable.setPlaceholder(Ui.emptyState("Nothing recurring yet",
            "Rent, subscriptions, insurance, salary: add them here, or let the app find them in your statements."));
        recurringTable.setRowFactory(tv -> {
            TableRow<RecurringExpense> row = new TableRow<>();
            row.setOnMouseClicked(e -> { if (e.getClickCount() == 2 && !row.isEmpty()) handleEditRecurring(); });
            return row;
        });
        recurringTable.setOnKeyPressed(e -> {
            if (Shortcuts.isDelete(e)) handleDeleteRecurring();
            else if (e.getCode() == KeyCode.ENTER) handleEditRecurring();
        });
        var nothingSelected = recurringTable.getSelectionModel().selectedItemProperty().isNull();
        editRecurringButton.disableProperty().bind(nothingSelected);
        deleteRecurringButton.disableProperty().bind(nothingSelected);

        recurringNameColumn.setCellValueFactory(c -> new javafx.beans.property.SimpleStringProperty(state.shownName(c.getValue())));
        recurringAmountColumn.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(Double item, boolean empty) {
                super.updateItem(item, empty);
                RecurringExpense r = empty || getTableRow() == null ? null : getTableRow().getItem();
                setText(r == null || item == null ? null : (r.isIncome() ? "+" : "")
                    + CurrencyManager.fmt(item, state.getCurrencyManager().resolveExpenseCurrency(r)));
            }
        });
        recurringFrequencyColumn.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(RecurrenceType item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.label());
            }
        });
        recurringMonthlyColumn.setCellValueFactory(c -> new javafx.beans.property.ReadOnlyObjectWrapper<>(c.getValue()));
        recurringMonthlyColumn.setComparator(java.util.Comparator.comparingDouble(this::monthly));
        recurringMonthlyColumn.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(RecurringExpense r, boolean empty) {
                super.updateItem(r, empty);
                setText(empty || r == null ? null : hasEnded(r) ? "Ended" : r.isExcluded() ? "Not counted" : (moneyIn(r) ? "+" : "") + fmt(monthly(r)));
            }
        });
        recurringTable.setFixedCellSize(ROW);
        recurringStartColumn.setCellFactory(col -> dateCell(""));
        recurringEndColumn.setCellFactory(col -> dateCell("Never"));
    }

    private static TableCell<RecurringExpense, LocalDate> dateCell(String whenMissing) {
        return new TableCell<>() {
            @Override
            protected void updateItem(LocalDate item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty ? null : item == null ? whenMissing : item.format(RecurringDialog.DAY));
            }
        };
    }

    public void refresh() {
        recurringTable.refresh();
        updateTotal();
        updateSuggestion();
    }

    /** What a month costs, under the amounts. Bills that aren't monthly get a column with their share of a month, which is what adds up. */
    private void updateTotal() {
        List<RecurringExpense> all = state.getRecurringList();
        // Only as tall as its rows, so the total follows the last one.
        recurringTable.setPrefHeight(all.isEmpty() ? 200 : HEADER + ROW * all.size());
        recurringTable.setMinHeight(Math.min(120, recurringTable.getPrefHeight()));
        Ui.show(rowButtons, !all.isEmpty());
        recurringMonthlyColumn.setVisible(all.stream().anyMatch(r -> r.getFrequency() != RecurrenceType.MONTHLY || hasEnded(r) || r.isExcluded()
            || state.toBase(r) != r.getAmount()));
        double in = all.stream().filter(RecurringController::moneyIn).mapToDouble(this::monthly).sum();
        double out = all.stream().filter(r -> !moneyIn(r)).mapToDouble(this::monthly).sum();
        totalBox.getChildren().clear();
        Ui.show(totalBox, in > 0 || out > 0);
        if (in > 0) totalBox.getChildren().add(totalRow("Money in a month", "+" + fmt(in), out <= 0));
        if (out > 0) totalBox.getChildren().add(totalRow(in > 0 ? "Bills a month" : "Total a month", fmt(out), in <= 0));
        if (in > 0 && out > 0) totalBox.getChildren().add(totalRow("Left over", (in < out ? "−" : "") + fmt(Math.abs(in - out)), true));
    }

    private static HBox totalRow(String what, String amount, boolean result) {
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        HBox row = new HBox(Ui.label(what, "ledger-label"), gap, Ui.label(amount, "ledger-amount"));
        row.getStyleClass().add(result ? "ledger-result" : "ledger-row");
        return row;
    }

    private static boolean hasEnded(RecurringExpense r) { return r.getEndDate() != null && r.getEndDate().isBefore(LocalDate.now()); }

    private static boolean moneyIn(RecurringExpense r) { return r.isIncome() || r.isRefund(); }

    /** Its share of an average month in the base currency; nothing when it ended or isn't counted. */
    private double monthly(RecurringExpense r) { return hasEnded(r) || r.isExcluded() ? 0 : state.toBase(r) * perMonth(r.getFrequency()); }

    /** How often a frequency comes round in an average month. */
    static double perMonth(RecurrenceType frequency) {
        return switch (frequency) {
            case DAILY -> 365.25 / 12;
            case WEEKLY -> 365.25 / 7 / 12;
            case BIWEEKLY -> 365.25 / 14 / 12;
            case MONTHLY -> 1;
            case QUARTERLY -> 1 / 3.0;
            case YEARLY -> 1 / 12.0;
        };
    }

    // ======================== SUGGESTIONS ========================

    /** Points to the repeating payments found in the statements but not tracked here yet. */
    private void updateSuggestion() {
        List<Checkup.Item> found = state.getCheckup().with(Checkup.Status.REVIEW);
        Ui.show(suggestionBox, !found.isEmpty());
        suggestionBox.getChildren().clear();
        if (found.isEmpty()) return;
        String names = found.stream().map(i -> UIUtils.truncate(state.title(i.payment()), 28)).distinct().limit(3)
            .collect(Collectors.joining(", "));
        suggestionBox.getChildren().add(Ui.notice("info",
            found.size() + " repeating payment" + (found.size() == 1 ? "" : "s") + " in your statements "
                + (found.size() == 1 ? "isn't" : "aren't") + " tracked here",
            names + (found.size() > 3 ? " and more" : ""),
            Ui.button("Check them", "secondary-button", () -> onOpenCheckup.run())));
    }

    /** Cheap content signature of the ledger rows that detection depends on. */
    static int ledgerSignature(List<Expense> all) {
        int h = all.size();
        for (Expense e : all) {
            if (e == null) continue;
            h = 31 * h + System.identityHashCode(e);
            h = 31 * h + java.util.Objects.hash(e.getDescription(), e.getCategory(), e.isExcluded(),
                e.isIncome(), e.isRefund(), e.getAmount(), e.getDate(), e.getTags());
        }
        return h;
    }

    /**
     * The first date on the series' cadence after {@code last} that is also after the newest
     * imported transaction: up to that date the statements are the record, so a generated
     * occurrence there would either repeat a real charge or invent one.
     */
    static LocalDate firstDateAfterImports(RecurrenceType frequency, LocalDate last, List<Expense> ledger) {
        LocalDate imported = ledger.stream().filter(e -> e.getImportId() != null && e.getDate() != null)
            .map(Expense::getDate).max(LocalDate::compareTo).orElse(last);
        int n = 1;
        LocalDate next = ExpenseManager.nthDate(frequency, last, n);
        while (!next.isAfter(imported)) next = ExpenseManager.nthDate(frequency, last, ++n);
        return next;
    }

    /**
     * Where "Make Recurring" starts the series for {@code expense}: after the newest entry with
     * the same description (so months already logged by hand aren't counted again), and for an
     * imported one also after everything imported so far (statements are the record up to there).
     */
    static LocalDate makeRecurringStart(Expense expense, RecurrenceType frequency, List<Expense> ledger) {
        String desc = expense.getDescription() == null ? "" : expense.getDescription().trim();
        LocalDate last = ledger.stream()
            .filter(e -> e.getRecurringId() == null && e.getDate() != null && e.getDescription() != null
                && e.getDescription().trim().equalsIgnoreCase(desc))
            .map(Expense::getDate).max(LocalDate::compareTo).orElse(expense.getDate());
        if (last.isBefore(expense.getDate())) last = expense.getDate();
        // Keep the transaction's own day of month; step from it, not from the newest entry.
        int n = 1;
        LocalDate next = ExpenseManager.nthDate(frequency, expense.getDate(), n);
        LocalDate after = last;
        if (expense.getImportId() != null) {
            LocalDate imported = ledger.stream().filter(e -> e.getImportId() != null && e.getDate() != null)
                .map(Expense::getDate).max(LocalDate::compareTo).orElse(last);
            if (imported.isAfter(after)) after = imported;
        }
        while (!next.isAfter(after)) next = ExpenseManager.nthDate(frequency, expense.getDate(), ++n);
        return next;
    }

    /**
     * The series for a payment found in the statements, in the currency and with the tags of its
     * latest charge. The real charges stay as they are (they are what the bank took). The series
     * starts at the next expected charge after everything imported so far, so it only fills in
     * what's still to come.
     */
    static RecurringExpense templateFrom(Subscription payment, List<Expense> ledger) {
        Expense latest = payment.latest();
        // A bill that varies is expected at its recent average, already in the base currency.
        RecurringExpense recurring = new RecurringExpense(payment.varies() ? payment.price() : latest.getAmount(),
            payment.category(), firstDateAfterImports(payment.frequency(), latest.getDate(), ledger),
            payment.name(), payment.frequency(), null);
        if (!payment.varies()) recurring.setCurrency(latest.getCurrency());
        recurring.setTags(latest.getTags());
        return recurring;
    }

    /**
     * Template for "Make Recurring" on a one-off expense: same amount/category/date/description
     * plus every flag that changes how it counts (income, refund, excluded), its currency, tags
     * and receipt. The import id is deliberately not carried (undoing that import must not
     * delete the series).
     */
    static RecurringExpense recurringFrom(Expense expense, RecurrenceType frequency, LocalDate endDate) {
        return recurringFrom(expense, frequency, endDate, expense.getDate());
    }

    /** As above, with the series' first date given (e.g. the next charge after this one). */
    static RecurringExpense recurringFrom(Expense expense, RecurrenceType frequency, LocalDate endDate, LocalDate start) {
        RecurringExpense recurring = new RecurringExpense(
            expense.getAmount(), expense.getCategory(), start,
            expense.getDescription() != null ? expense.getDescription() : "",
            frequency, endDate);
        recurring.setIncome(expense.isIncome());
        recurring.setRefund(expense.isRefund());
        recurring.setExcluded(expense.isExcluded());
        recurring.setCurrency(expense.getCurrency());
        recurring.setTags(expense.getTags());
        recurring.setReceiptPath(expense.getReceiptPath());
        return recurring;
    }

    // ======================== ACTIONS ========================

    @FXML
    private void handleAddRecurring() { RecurringDialog.open(state, null); }

    @FXML
    private void handleEditRecurring() {
        RecurringExpense selected = recurringTable.getSelectionModel().getSelectedItem();
        if (selected != null) RecurringDialog.open(state, selected);
    }

    @FXML
    private void handleDeleteRecurring() {
        RecurringExpense selected = recurringTable.getSelectionModel().getSelectedItem();
        if (selected == null) return;
        String problem = RecurringDialog.run(state,
            List.of(new DeleteRecurringExpenseCommand(state.getManager(), selected)), null);
        UIUtils.showMessage(problem == null ? "" : problem, true, recurringErrorLabel);
        if (problem == null) state.confirmWithUndo("Deleted, with every date it added");
    }

    /**
     * Carries over the fields the form does not expose (refund/excluded flags, currency, tags,
     * import id, receipt) so editing amount/date/etc. doesn't silently drop them.
     */
    static void copyNonFormFields(RecurringExpense from, RecurringExpense to) {
        if (from == null || to == null) return;
        to.setIncome(from.isIncome());
        to.setRefund(from.isRefund());
        to.setExcluded(from.isExcluded());
        to.setCurrency(from.getCurrency());
        to.setTags(from.getTags());
        to.setImportId(from.getImportId());
        to.setReceiptPath(from.getReceiptPath());
    }

    private String fmt(double amount) { return UIUtils.fmt(amount, state.getCurrencySymbol()); }
}
