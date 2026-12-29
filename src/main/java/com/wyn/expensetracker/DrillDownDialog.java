package com.wyn.expensetracker;

import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.control.cell.PropertyValueFactory;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;

public class DrillDownDialog {

    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.ENGLISH);

    /** Amount in base currency; refunds are negative because they reduce spend. */
    public static double signedBaseAmount(Expense e, CurrencyManager cm) {
        double base = cm != null ? cm.toBase(e.getAmount(), e.getCurrency()) : e.getAmount();
        return e.isRefund() ? -base : base;
    }

    static void show(SharedState state, String title, List<Expense> expenses) {
        if (expenses == null || expenses.isEmpty()) return;
        Stage owner = state.getStage();
        String currencySymbol = state.getCurrencySymbol();
        CurrencyManager cm = state.getCurrencyManager();

        Stage dialog = new Stage();
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.initOwner(owner);
        dialog.setTitle(title);

        Label header = new Label(title);
        header.getStyleClass().add("section-title");

        TableView<Expense> table = new TableView<>(FXCollections.observableArrayList(expenses));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);

        // Amounts are shown in base currency (refunds negative) so rows sum to the total.
        TableColumn<Expense, Double> amountCol = new TableColumn<>("Amount");
        amountCol.setCellValueFactory(cd -> new javafx.beans.property.SimpleObjectProperty<>(
            signedBaseAmount(cd.getValue(), cm)));
        amountCol.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(Double item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : UIUtils.fmt(item, currencySymbol));
            }
        });

        TableColumn<Expense, String> categoryCol = new TableColumn<>("Category");
        categoryCol.setCellValueFactory(new PropertyValueFactory<>("category"));

        TableColumn<Expense, LocalDate> dateCol = new TableColumn<>("Date");
        dateCol.setCellValueFactory(new PropertyValueFactory<>("date"));
        dateCol.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(LocalDate item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.format(DATE_FORMAT));
            }
        });

        TableColumn<Expense, String> descCol = new TableColumn<>("Description");
        // Lists the actual charges, so the bank's text stays visible next to a name the user gave.
        descCol.setCellValueFactory(cd -> {
            Expense e = cd.getValue();
            String name = state.getPayeeNames().nameFor(e.getDescription()), bank = e.getDescription() == null ? "" : MerchantNames.withoutCapitals(e.getDescription());
            return new javafx.beans.property.SimpleStringProperty(name == null ? bank : name + " · " + bank);
        });

        amountCol.getStyleClass().add("amount-column");
        amountCol.setMinWidth(110);
        dateCol.setMinWidth(100);
        dateCol.setMaxWidth(120);
        descCol.setPrefWidth(300);
        table.getColumns().addAll(dateCol, descCol, categoryCol, amountCol);
        table.setPrefHeight(400);

        double total = expenses.stream()
            .mapToDouble(e -> signedBaseAmount(e, cm))
            .sum();
        Label summary = new Label(expenses.size() + (expenses.size() == 1 ? " transaction · " : " transactions · ")
            + UIUtils.fmt(total, currencySymbol));
        summary.getStyleClass().add("summary-total");

        Button closeBtn = new Button("Close");
        closeBtn.getStyleClass().add("secondary-button");
        closeBtn.setOnAction(e -> dialog.close());
        HBox buttons = new HBox(closeBtn);
        buttons.setAlignment(Pos.CENTER_RIGHT);

        VBox content = new VBox(12, new VBox(4, header, summary), table, buttons);
        content.setPadding(new Insets(20));
        content.getStyleClass().add("root-pane");

        Scene scene = new Scene(content, 760, 560);
        scene.getStylesheets().add(DrillDownDialog.class.getResource("/styles.css").toExternalForm());
        dialog.setScene(scene);
        dialog.show();
    }
}
