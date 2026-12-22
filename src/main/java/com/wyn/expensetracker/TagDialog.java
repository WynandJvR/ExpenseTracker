package com.wyn.expensetracker;

import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.FlowPane;
import javafx.stage.Window;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.Function;

/** Pick tags by clicking them, or type new ones. */
final class TagDialog {
    private TagDialog() {}

    /** @param save stores the chosen tags; returns what went wrong, or null */
    static void open(Window owner, Collection<String> current, Collection<String> known, Function<Set<String>, String> save) {
        TextField typed = new TextField();
        form(owner, current, known, save, typed).show(typed);
    }

    static FormDialog form(Window owner, Collection<String> current, Collection<String> known,
                           Function<Set<String>, String> save, TextField typed) {
        FlowPane chips = new FlowPane(8, 8);
        Set<String> all = new LinkedHashSet<>(known);
        all.addAll(current);
        for (String tag : all) chips.getChildren().add(chip(tag, current.contains(tag)));

        typed.setPromptText("Type a new tag and press Enter");
        typed.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() != KeyCode.ENTER || clean(typed.getText()).isEmpty()) return; // Enter on an empty field saves
            addTyped(chips, typed);
            e.consume();
        });
        return new FormDialog(owner, "Tags", "Save")
            .note("Tags group transactions across categories, like a holiday or a work trip.")
            .add(chips, typed)
            .onSubmit(() -> {
                addTyped(chips, typed);
                Set<String> chosen = new LinkedHashSet<>();
                chips.getChildren().forEach(n -> { if (((ToggleButton) n).isSelected()) chosen.add(((ToggleButton) n).getText()); });
                return save.apply(chosen);
            });
    }

    private static void addTyped(FlowPane chips, TextField typed) {
        String tag = clean(typed.getText());
        typed.clear();
        if (tag.isEmpty()) return;
        for (var n : chips.getChildren()) {
            if (((ToggleButton) n).getText().equalsIgnoreCase(tag)) {
                ((ToggleButton) n).setSelected(true);
                return;
            }
        }
        chips.getChildren().add(chip(tag, true));
        if (chips.getScene() != null) chips.getScene().getWindow().sizeToScene();
    }

    private static ToggleButton chip(String tag, boolean selected) {
        ToggleButton chip = new ToggleButton(tag);
        chip.getStyleClass().add("tag-chip");
        chip.setSelected(selected);
        return chip;
    }

    /** Without the characters the tag file uses as separators. */
    static String clean(String typed) { return typed == null ? "" : typed.replaceAll("[|,\"\\n\\r]", "").trim(); }
}
