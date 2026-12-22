package com.wyn.expensetracker;

import javafx.beans.property.SimpleObjectProperty;
import javafx.collections.FXCollections;
import javafx.css.PseudoClass;
import javafx.fxml.FXML;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.VBox;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/** The Debts screen: what's owed, when it will be paid off, and the payments so far. */
public class DebtController {

    @FXML private GridPane kpiGrid;
    @FXML private Label totalDebtLabel;
    @FXML private Label totalDebtSub;
    @FXML private Label monthlyPaymentsLabel;
    @FXML private Label totalInterestLabel;
    @FXML private Label totalPaidLabel;
    @FXML private Label totalPaidSub;

    @FXML private TableView<Debt> debtTable;
    @FXML private TableColumn<Debt, Debt> debtNameColumn;
    @FXML private TableColumn<Debt, Debt> debtRateColumn;
    @FXML private TableColumn<Debt, Debt> debtPaymentColumn;
    @FXML private TableColumn<Debt, Debt> debtEndColumn;
    @FXML private TableColumn<Debt, Debt> debtProgressColumn;
    @FXML private TableColumn<Debt, Debt> debtBalanceColumn;
    @FXML private Button recordButton;
    @FXML private Button editButton;
    @FXML private Button scheduleButton;
    @FXML private Button deleteButton;

    @FXML private VBox paymentsCard;
    @FXML private TableView<DebtPayment> paymentTable;
    @FXML private TableColumn<DebtPayment, DebtPayment> paymentDateColumn;
    @FXML private TableColumn<DebtPayment, DebtPayment> paymentDebtColumn;
    @FXML private TableColumn<DebtPayment, DebtPayment> paymentNoteColumn;
    @FXML private TableColumn<DebtPayment, DebtPayment> paymentAmountColumn;

    /** Schedule rows for instalments already paid. */
    private static final PseudoClass PAID = PseudoClass.getPseudoClass("paid");
    /** Schedule rows assumed paid (before the first statement, or estimated). */
    private static final PseudoClass ASSUMED = PseudoClass.getPseudoClass("assumed");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH);

    private SharedState state;
    private boolean initialized = false;

    public void init(SharedState state) {
        this.state = state;
        if (initialized) return;
        initialized = true;
        Ui.responsive(kpiGrid, 190, 4);
        setupDebtTable();
        setupPaymentTable();
    }

    public void refresh() {
        Debt selected = debtTable.getSelectionModel().getSelectedItem();
        debtTable.setItems(FXCollections.observableArrayList(state.getDebts()));
        // Tall enough for the debts there are, so there's no empty table to look at.
        debtTable.setPrefHeight(Math.max(state.getDebts().isEmpty() ? 150 : 0, 56 + 37 * Math.min(8, state.getDebts().size())));
        debtTable.getItems().stream().filter(d -> selected != null && d.getId().equals(selected.getId())
            || debtTable.getItems().size() == 1).findFirst().ifPresent(debtTable.getSelectionModel()::select);

        List<DebtPayment> newestFirst = new ArrayList<>(state.getDebtPayments());
        newestFirst.sort(Comparator.comparing(DebtPayment::getDate).reversed());
        paymentTable.setItems(FXCollections.observableArrayList(newestFirst));
        Ui.show(paymentsCard, !newestFirst.isEmpty());
        Ui.show(kpiGrid, !state.getDebts().isEmpty());
        updateSummary();
    }

    // ======================== TABLES ========================

    private void setupDebtTable() {
        debtTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        debtTable.setPlaceholder(Ui.emptyState("No debts or loans", "Add one to see when it will be paid off."));
        debtTable.setRowFactory(tv -> {
            TableRow<Debt> row = new TableRow<>();
            row.setOnMouseClicked(e -> { if (e.getClickCount() == 2 && !row.isEmpty()) handleEditDebt(); });
            return row;
        });
        debtTable.setOnKeyPressed(e -> {
            if (Shortcuts.isDelete(e)) handleDeleteDebt();
            else if (e.getCode() == KeyCode.ENTER) handleEditDebt();
        });
        var none = debtTable.getSelectionModel().selectedItemProperty().isNull();
        for (Button b : List.of(recordButton, editButton, scheduleButton, deleteButton)) b.disableProperty().bind(none);

        text(debtNameColumn, Debt::getName);
        text(debtRateColumn, d -> java.math.BigDecimal.valueOf(d.getAnnualRate()).stripTrailingZeros().toPlainString() + "%");
        text(debtPaymentColumn, d -> fmt(monthlyPayment(d), d));
        text(debtEndColumn, this::endText);
        text(debtBalanceColumn, d -> {
            Debt.BalanceStatus status = state.debtStatus(d);
            return status.balance <= 0.01 ? "Paid off" : (status.estimated ? "about " : "") + fmt(status.balance, d);
        });
        debtProgressColumn.setCellValueFactory(c -> new SimpleObjectProperty<>(c.getValue()));
        debtProgressColumn.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(Debt debt, boolean empty) {
                super.updateItem(debt, empty);
                if (empty || debt == null) {
                    setGraphic(null);
                    return;
                }
                // Share of the loan repaid, from the month-by-month balance.
                double left = state.debtStatus(debt).balance;
                double progress = debt.getPrincipal() > 0 ? Math.max(0, Math.min(1, 1 - left / debt.getPrincipal())) : 1;
                ProgressBar bar = new ProgressBar(progress);
                bar.setPrefWidth(90);
                if (progress >= 1) bar.getStyleClass().add("progress-done");
                Label percent = Ui.label(String.format("%.0f%%", progress * 100), "muted-text");
                percent.setGraphic(bar);
                percent.setGraphicTextGap(8);
                setGraphic(percent);
            }
        });
    }

    private void setupPaymentTable() {
        paymentTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        text(paymentDateColumn, p -> p.getDate().format(DAY));
        text(paymentDebtColumn, p -> debtOf(p) == null ? "" : debtOf(p).getName());
        text(paymentNoteColumn, DebtPayment::getNote);
        text(paymentAmountColumn, p -> debtOf(p) == null ? UIUtils.fmt(p.getAmount(), state.getCurrencySymbol())
            : fmt(p.getAmount(), debtOf(p)));
        MenuItem delete = new MenuItem("Delete payment");
        delete.setOnAction(e -> deletePayment());
        paymentTable.setContextMenu(new ContextMenu(delete));
        paymentTable.setOnKeyPressed(e -> { if (Shortcuts.isDelete(e)) deletePayment(); });
    }

    private static <T> void text(TableColumn<T, T> column, Function<T, String> text) {
        column.setCellValueFactory(c -> new SimpleObjectProperty<>(c.getValue()));
        column.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(T item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : text.apply(item));
            }
        });
    }

    private Debt debtOf(DebtPayment payment) {
        return state.getDebts().stream().filter(d -> d.getId().equals(payment.getDebtId())).findFirst().orElse(null);
    }

    private static double monthlyPayment(Debt debt) {
        return debt.getMonthlyPayment() > 0 ? debt.getMonthlyPayment() : debt.calculateMonthlyPayment();
    }

    private String endText(Debt debt) {
        double left = state.debtStatus(debt).balance;
        if (left <= 0.01) return "";
        int months = monthsLeft(left, debt.getAnnualRate(), monthlyPayment(debt));
        return months < 0 ? "Never at this rate" : YearMonth.now().plusMonths(months).format(MONTH);
    }

    /** Payments still needed to clear the balance, or -1 when they don't even cover the interest. */
    static int monthsLeft(double balance, double annualRate, double payment) {
        if (balance <= 0.01) return 0;
        double rate = annualRate / 100 / 12;
        if (payment <= balance * rate || payment <= 0) return -1;
        double months = rate == 0 ? balance / payment : -Math.log(1 - balance * rate / payment) / Math.log(1 + rate);
        return (int) Math.ceil(months - 1e-6);
    }

    // ======================== SUMMARY ========================

    private void updateSummary() {
        double owed = 0, monthly = 0, interest = 0, paid = 0, assumed = 0;
        boolean estimated = false;
        for (Debt debt : state.getDebts()) {
            Debt.BalanceStatus status = state.debtStatus(debt);
            // Summed across debts, so converted to the base currency.
            owed += state.debtToBase(debt, status.balance);
            if (status.balance > 0.01) monthly += state.debtToBase(debt, monthlyPayment(debt));
            interest += state.debtToBase(debt, debt.getTotalInterest());
            paid += state.debtToBase(debt, status.totalPaidInclAssumed());
            assumed += state.debtToBase(debt, status.assumedPaid);
            estimated |= status.estimated;
        }
        String symbol = state.getCurrencySymbol();
        totalDebtLabel.setText(UIUtils.fmt(owed, symbol));
        totalDebtSub.setText(estimated ? "Estimated from the schedule" : "Across all debts");
        monthlyPaymentsLabel.setText(UIUtils.fmt(monthly, symbol));
        totalInterestLabel.setText(UIUtils.fmt(interest, symbol));
        totalPaidLabel.setText(UIUtils.fmt(paid, symbol));
        totalPaidSub.setText(assumed <= 0.005 ? "Recorded and matched payments"
            : "Includes " + UIUtils.fmt(assumed, symbol) + (estimated ? " assumed from the schedule" : " from before your first statement"));
    }

    // ======================== ACTIONS ========================

    @FXML
    private void handleAddDebt() { DebtDialog.open(state, null); }

    @FXML
    private void handleEditDebt() {
        Debt selected = debtTable.getSelectionModel().getSelectedItem();
        if (selected != null) DebtDialog.open(state, selected);
    }

    @FXML
    private void handleRecordPayment() { DebtDialog.recordPayment(state, debtTable.getSelectionModel().getSelectedItem()); }

    @FXML
    private void handleDeleteDebt() {
        Debt selected = debtTable.getSelectionModel().getSelectedItem();
        if (selected == null) return;
        int at = state.getDebts().indexOf(selected);
        List<DebtPayment> payments = state.getDebtPayments().stream().filter(p -> p.getDebtId().equals(selected.getId())).toList();
        List<Debt> debts = new ArrayList<>(state.getDebts());
        debts.remove(selected);
        List<DebtPayment> others = new ArrayList<>(state.getDebtPayments());
        others.removeAll(payments);
        report(DebtDialog.save(state, debts, others), "Deleted " + selected.getName(), () -> {
            List<Debt> back = new ArrayList<>(state.getDebts());
            back.add(Math.min(at, back.size()), selected);
            List<DebtPayment> all = new ArrayList<>(state.getDebtPayments());
            all.addAll(payments);
            return DebtDialog.save(state, back, all);
        });
    }

    private void deletePayment() {
        DebtPayment selected = paymentTable.getSelectionModel().getSelectedItem();
        if (selected == null) return;
        List<DebtPayment> others = new ArrayList<>(state.getDebtPayments());
        others.remove(selected);
        report(DebtDialog.save(state, null, others), "Payment deleted", () -> {
            List<DebtPayment> all = new ArrayList<>(state.getDebtPayments());
            all.add(selected);
            return DebtDialog.save(state, null, all);
        });
    }

    /** Says what happened, offering to undo it. Problems from either are shown the same way. */
    private static void report(String problem, String done, java.util.function.Supplier<String> undo) {
        if (problem != null) {
            Toast.show(problem);
            return;
        }
        Toast.show(done, "Undo", () -> {
            String failed = undo.get();
            if (failed != null) Toast.show(failed);
        });
    }

    @FXML
    private void handleViewSchedule() {
        DialogPane pane = new DialogPane();
        Alert dialog = new Alert(Alert.AlertType.NONE);
        dialog.setDialogPane(schedulePane(debtTable.getSelectionModel().getSelectedItem(), pane));
        dialog.initOwner(state.getStage());
        dialog.setTitle("Repayment schedule");
        dialog.showAndWait();
    }

    private DialogPane schedulePane(Debt selected, DialogPane pane) {
        List<Debt.AmortizationEntry> schedule = selected.getAmortizationSchedule();
        Debt.BalanceStatus scheduleStatus = state.debtStatus(selected);
        double totalPaid = scheduleStatus.totalPaid;
        LocalDate today = LocalDate.now();

        TableView<Debt.AmortizationEntry> scheduleTable = new TableView<>(FXCollections.observableArrayList(schedule));
        scheduleTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        scheduleTable.getColumns().add(scheduleColumn("#", e -> String.valueOf(e.month), 50, false));
        scheduleTable.getColumns().add(scheduleColumn("Date", e -> e.date.format(DAY), 110, false));
        scheduleTable.getColumns().add(scheduleColumn("Payment", e -> fmt(e.payment, selected), 110, true));
        scheduleTable.getColumns().add(scheduleColumn("Off the loan", e -> fmt(e.principal, selected), 110, true));
        scheduleTable.getColumns().add(scheduleColumn("Interest", e -> fmt(e.interest, selected), 110, true));
        scheduleTable.getColumns().add(scheduleColumn("Still owed", e -> fmt(e.remainingBalance, selected), 120, true));
        scheduleTable.setPrefHeight(480);

        // Highlight rows based on current progress
        scheduleTable.setRowFactory(tv -> new TableRow<Debt.AmortizationEntry>() {
            @Override
            protected void updateItem(Debt.AmortizationEntry item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    pseudoClassStateChanged(PAID, false);
                    pseudoClassStateChanged(ASSUMED, false);
                } else {
                    boolean assumed = item.month <= scheduleStatus.assumedPeriods;
                    boolean paid;
                    if (assumed) {
                        paid = true;
                    } else if (scheduleStatus.estimated) {
                        paid = !item.date.isAfter(today);   // estimated: assume due instalments were paid
                    } else {
                        // Recorded payments cover the instalments after the assumed ones.
                        double cumulativeScheduled = 0;
                        for (Debt.AmortizationEntry en : schedule) {
                            if (en.month > item.month) break;
                            if (en.month > scheduleStatus.assumedPeriods) cumulativeScheduled += en.payment;
                        }
                        paid = cumulativeScheduled <= totalPaid + 0.005;
                    }
                    pseudoClassStateChanged(PAID, paid && !assumed);
                    pseudoClassStateChanged(ASSUMED, assumed);
                }
            }
        });

        // Open at the next payment rather than years ago.
        int next = 0;
        while (next < schedule.size() - 1 && !schedule.get(next).date.isAfter(today)) next++;
        scheduleTable.scrollTo(Math.max(0, next - 3));

        UIUtils.applyStylesheet(pane);
        pane.setHeaderText(selected.getName() + ": repayment schedule");
        pane.setContent(new VBox(12, Ui.wrapped(fmt(selected.getTotalCost(), selected) + " in total, of which "
            + fmt(selected.getTotalInterest(), selected) + " is interest. Paid instalments are highlighted.", "muted-text"), scheduleTable));
        pane.getButtonTypes().add(ButtonType.CLOSE);
        pane.setPrefWidth(740);
        return pane;
    }

    private static TableColumn<Debt.AmortizationEntry, Debt.AmortizationEntry> scheduleColumn(
            String title, Function<Debt.AmortizationEntry, String> text, double width, boolean amount) {
        TableColumn<Debt.AmortizationEntry, Debt.AmortizationEntry> column = new TableColumn<>(title);
        text(column, text);
        column.setPrefWidth(width);
        if (amount) column.getStyleClass().add("amount-column");
        return column;
    }

    /** In the debt's own currency. */
    private String fmt(double amount, Debt debt) {
        return CurrencyManager.CURRENCIES.containsKey(debt.getCurrency()) ? CurrencyManager.fmt(amount, debt.getCurrency())
            : UIUtils.fmt(amount, state.getCurrencySymbol());
    }
}
