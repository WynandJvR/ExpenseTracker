package com.wyn.expensetracker;

import javafx.collections.FXCollections;
import javafx.geometry.Pos;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeSet;

/** What one unit of each foreign currency is worth in the main currency. */
final class ExchangeRatesDialog {
    private final SharedState state;
    private final String base;
    private final VBox rows = new VBox(8);
    private final Map<String, TextField> fields = new LinkedHashMap<>();

    private ExchangeRatesDialog(SharedState state) {
        this.state = state;
        this.base = state.getCurrencyManager().getBaseCurrency();
    }

    static void open(SharedState state) { form(state).show(null); }

    static FormDialog form(SharedState state) { return new ExchangeRatesDialog(state).form(); }

    private FormDialog form() {
        // The currencies in use, whether or not they have a rate yet.
        TreeSet<String> codes = new TreeSet<>(state.getCurrencyManager().getExchangeRates().keySet());
        for (Expense e : state.getExpenseList()) if (e.getCurrency() != null) codes.add(e.getCurrency());
        codes.remove(base);
        codes.forEach(this::addRow);

        ComboBox<String> more = new ComboBox<>(FXCollections.observableArrayList(CurrencyManager.getCurrencyCodes()));
        more.getItems().remove(base);
        more.getItems().removeAll(codes);
        more.setPromptText("Add a currency");
        more.setOnAction(e -> {
            String code = more.getValue();
            if (code == null || fields.containsKey(code)) return;
            addRow(code);
            fields.get(code).requestFocus();
            rows.getScene().getWindow().sizeToScene();
        });
        return new FormDialog(state.getStage(), "Exchange rates", "Save")
            .note("How much one unit of each currency is worth in " + CurrencyManager.getDisplayName(base)
                + ". Without a rate, amounts are counted 1:1.")
            .add(rows, more)
            .onSubmit(this::save);
    }

    private void addRow(String code) {
        Double rate = state.getCurrencyManager().getExchangeRates().get(code);
        TextField field = new TextField(rate == null ? "" : String.valueOf(rate));
        field.setPrefWidth(120);
        fields.put(code, field);
        Label label = Ui.label("1 " + CurrencyManager.getDisplayName(code) + " =");
        label.setMinWidth(200);
        HBox row = new HBox(8, label, field, Ui.label(base, "muted-text"));
        row.setAlignment(Pos.CENTER_LEFT);
        rows.getChildren().add(row);
    }

    private String save() {
        Map<String, Double> rates = new LinkedHashMap<>();
        for (Map.Entry<String, TextField> e : fields.entrySet()) {
            String text = e.getValue().getText().trim().replace(',', '.');
            if (text.isEmpty()) continue;
            try {
                double rate = Double.parseDouble(text);
                if (!(rate > 0) || !Double.isFinite(rate)) throw new NumberFormatException();
                rates.put(e.getKey(), rate);
            } catch (NumberFormatException ex) {
                return "The rate for " + e.getKey() + " needs to be a number above zero, like 18.25.";
            }
        }
        try {
            state.getStorage().saveExchangeRates(base, rates);
        } catch (IOException ex) {
            return "Couldn't save: " + ex.getMessage();
        }
        state.getCurrencyManager().setExchangeRates(rates);
        state.invalidateSpendCache();
        state.requestRefresh();
        Toast.show("Exchange rates saved");
        return null;
    }
}
