package com.wyn.expensetracker;

import javafx.collections.FXCollections;
import javafx.scene.Node;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.VBox;
import javafx.stage.Popup;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** A searchable list of categories: type to narrow it, Enter or click to choose, or create a new one. */
final class CategoryPicker {
    /** Prefix of the "create this" row; the rest of the row is the name as typed. */
    private static final String CREATE = "+ Create ";

    private CategoryPicker() {}

    static void show(Node below, List<String> categories, String current, Consumer<String> onPick) {
        TextField search = new TextField();
        search.setPromptText("Find or create a category");
        ListView<String> list = new ListView<>(FXCollections.observableArrayList(categories));
        list.setPrefSize(250, 270);
        Popup popup = UIUtils.popup(new VBox(8, search, list));

        Runnable pick = () -> {
            String chosen = list.getSelectionModel().getSelectedItem();
            if (chosen == null) return;
            popup.hide();
            String name = chosen.startsWith(CREATE) ? search.getText().trim() : chosen;
            if (!name.equals(current)) onPick.accept(name);
        };
        list.setCellFactory(lv -> {
            ListCell<String> cell = new ListCell<>() {
                @Override
                protected void updateItem(String item, boolean empty) {
                    super.updateItem(item, empty);
                    setText(empty ? null : item);
                }
            };
            cell.setOnMouseClicked(e -> { if (!cell.isEmpty()) pick.run(); });
            return cell;
        });
        search.textProperty().addListener((obs, was, typed) -> {
            list.getItems().setAll(matching(categories, typed));
            list.getSelectionModel().selectFirst();
        });
        // Arrow keys move through the list while the cursor stays in the search box.
        search.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.DOWN) list.getSelectionModel().selectNext();
            else if (e.getCode() == KeyCode.UP) list.getSelectionModel().selectPrevious();
            else if (e.getCode() == KeyCode.ENTER) pick.run();
            else return;
            list.scrollTo(Math.max(0, list.getSelectionModel().getSelectedIndex() - 2));
            e.consume();
        });

        list.getSelectionModel().select(current);
        UIUtils.showBelow(popup, below);
        list.scrollTo(Math.max(0, list.getSelectionModel().getSelectedIndex() - 2));
        search.requestFocus();
    }

    /** Names containing what was typed, those starting with it first, then an offer to create it. */
    static List<String> matching(List<String> categories, String typed) {
        String wanted = typed == null ? "" : typed.trim();
        if (wanted.isEmpty()) return new ArrayList<>(categories);
        String lower = wanted.toLowerCase(Locale.ROOT);
        List<String> starts = new ArrayList<>(), contains = new ArrayList<>();
        boolean exact = false;
        for (String c : categories) {
            String name = c.toLowerCase(Locale.ROOT);
            exact |= name.equals(lower);
            if (name.startsWith(lower)) starts.add(c);
            else if (name.contains(lower)) contains.add(c);
        }
        starts.addAll(contains);
        if (!exact && wanted.length() <= ExpenseManager.MAX_CATEGORY_LENGTH) starts.add(CREATE + "“" + wanted + "”");
        return starts;
    }
}
