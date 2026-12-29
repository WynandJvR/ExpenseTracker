package com.wyn.expensetracker;

import javafx.geometry.Pos;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/** Receipts from the user's email that may belong to another payment, each next to the likely one, to approve first. */
final class ReceiptsDialog {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    private ReceiptsDialog() {}

    /** @param attach attaches the ticked ones; returns what went wrong, or null */
    static FormDialog form(SharedState state, List<ReceiptMatcher.Match> found, Function<List<ReceiptMatcher.Match>, String> attach) {
        Map<CheckBox, ReceiptMatcher.Match> choices = new LinkedHashMap<>();
        VBox rows = new VBox();
        for (ReceiptMatcher.Match m : found) {
            CheckBox tick = new CheckBox();
            tick.setSelected(true);
            tick.setAccessibleText(m.shop());
            choices.put(tick, m);
            VBox text = new VBox(1, Ui.label(m.shop(), "list-row-title"), Ui.label("Paid: " + state.title(m.payment()), "faint-text"),
                Ui.label("Email: " + m.subject(), "faint-text"));
            text.setMinWidth(0);
            text.setPrefWidth(0);
            HBox.setHgrow(text, Priority.ALWAYS);
            VBox amount = new VBox(1, Ui.label(CurrencyManager.fmt(m.payment().getAmount(),
                state.getCurrencyManager().resolveExpenseCurrency(m.payment())), "list-row-amount"), Ui.label(m.payment().getDate().format(DAY), "faint-text"));
            amount.setAlignment(Pos.CENTER_RIGHT);
            amount.setMinWidth(Region.USE_PREF_SIZE);
            HBox row = new HBox(12, tick, text, amount);
            row.setAlignment(Pos.CENTER_LEFT);
            row.getStyleClass().add("check-row");
            rows.getChildren().add(row);
        }
        ScrollPane scroll = new ScrollPane(rows);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setPrefViewportHeight(Math.min(400, found.size() * 68));
        scroll.getStyleClass().add("scroll-pane");
        rows.setStyle("-fx-padding: 0 14 0 0;"); // room for the scroll bar
        return new FormDialog(state.getStage(), found.size() == 1 ? "Is this the right receipt?" : "Are these " + found.size() + " receipts right?", "Attach")
            .note("These seem to fit, but the shop's name or the total isn't clear enough to add them without asking. Untick any that are wrong. A copy of each receipt is kept with your data; the rest of your email isn't.")
            .add(scroll)
            .width(620)
            .withoutEnter()
            .onSubmit(() -> {
                List<ReceiptMatcher.Match> chosen = choices.entrySet().stream().filter(c -> c.getKey().isSelected()).map(Map.Entry::getValue).toList();
                return chosen.isEmpty() ? "Tick at least one, or press Cancel." : attach.apply(chosen);
            });
    }
}
