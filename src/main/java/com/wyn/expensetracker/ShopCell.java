package com.wyn.expensetracker;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** One shop in the grouped list: who, how often, how much, and its category to click and change. */
final class ShopCell extends ListCell<Shop> {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    private final SharedState state;
    private final Label name = Ui.label("", "list-row-title");
    private final Label detail = Ui.label("", "faint-text");
    private final Label amount = Ui.label("", "list-row-amount");
    private final Button category;
    private final Button rename;
    private final HBox row;

    ShopCell(SharedState state, BiConsumer<Shop, Node> pickCategory, Consumer<Shop> renameShop, Consumer<Shop> open) {
        this.state = state;
        category = Ui.button("", "category-pill", () -> pickCategory.accept(getItem(), this.category()));
        rename = Ui.button("Rename", "ghost-button", () -> renameShop.accept(getItem()));
        VBox text = new VBox(1, name, detail);
        text.setMinWidth(0);
        HBox.setHgrow(text, Priority.ALWAYS);
        // The same width in every row, so amounts and categories line up.
        text.setPrefWidth(0);
        category.setPrefWidth(180);
        category.setMinWidth(Region.USE_PREF_SIZE);
        category.setAlignment(Pos.CENTER_LEFT);
        amount.setMinWidth(Region.USE_PREF_SIZE);
        rename.setMinWidth(Region.USE_PREF_SIZE);
        row = new HBox(12, text, amount, category, rename);
        row.setAlignment(Pos.CENTER_LEFT);
        setPrefWidth(0); // long names are cut off rather than making the list scroll sideways
        setOnMouseClicked(e -> {
            if (e.getButton() == MouseButton.PRIMARY && e.getClickCount() == 2 && !isEmpty()) open.accept(getItem());
        });
        HoverTip.install(text, () -> isEmpty() ? null : "Double-click to see " + (getItem().rows().size() == 1 ? "it" : "them all"));
    }

    private Button category() { return category; }

    @Override
    protected void updateItem(Shop shop, boolean empty) {
        super.updateItem(shop, empty);
        if (empty || shop == null) {
            setGraphic(null);
            return;
        }
        Expense latest = shop.latest();
        name.setText(state.title(latest));
        int n = shop.rows().size();
        String bank = state.getPayeeNames().nameFor(latest.getDescription()) == null ? "" : " · " + latest.getDescription();
        String when = latest.getDate().isAfter(LocalDate.now()) ? "next on " : n == 1 ? "on " : "last on ";
        detail.setText((n == 1 ? "once, " : n + " times, ") + when + latest.getDate().format(DAY) + bank);
        double total = shop.rows().stream().mapToDouble(e -> DrillDownDialog.signedBaseAmount(e, state.getCurrencyManager())).sum();
        amount.setText((latest.isIncome() ? "+" : "") + UIUtils.fmt(total, state.getCurrencySymbol()));
        String shared = shop.category();
        boolean missing = TransactionClassifier.UNCATEGORIZED.equals(shared);
        category.setText(missing ? "Choose category" : shared == null ? "Several categories" : shared);
        category.getStyleClass().remove("category-missing");
        if (missing) category.getStyleClass().add("category-missing");
        category.setDisable(shop.editable().isEmpty());
        rename.setVisible(!shop.key().isEmpty());
        setGraphic(row);
    }
}
