package com.wyn.expensetracker;

import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.AccessibleRole;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.util.List;

/** Small building blocks shared by every screen, so the same thing always looks the same. */
final class Ui {

    private Ui() {}

    static Label label(String text, String... styleClasses) {
        Label l = new Label(text);
        l.getStyleClass().addAll(styleClasses);
        return l;
    }

    static Label wrapped(String text, String... styleClasses) {
        Label l = label(text, styleClasses);
        l.setWrapText(true);
        l.setMinHeight(Region.USE_PREF_SIZE); // never cut to one line when space is tight
        return l;
    }

    static Button button(String text, String styleClass, Runnable action) {
        Button b = new Button(text);
        b.getStyleClass().add(styleClass);
        b.setOnAction(e -> action.run());
        return b;
    }

    /** Pushes whatever follows it in an HBox to the right. */
    static Region spacer() {
        Region r = new Region();
        HBox.setHgrow(r, Priority.ALWAYS);
        return r;
    }

    /** Shows or hides a node, also taking it out of the layout when hidden. */
    static void show(Node node, boolean shown) {
        node.setVisible(shown);
        node.setManaged(shown);
    }

    /** Makes a card or row act like a button, for the mouse and the keyboard alike. */
    static void clickable(Node node, Runnable action) {
        node.getStyleClass().add("clickable");
        node.setFocusTraversable(true);
        node.setAccessibleRole(AccessibleRole.BUTTON);
        node.setOnMouseClicked(e -> { if (e.getButton() == MouseButton.PRIMARY) action.run(); });
        node.setOnKeyPressed(e -> {
            // A button inside the row handles its own keys.
            if (e.getTarget() != node || e.getCode() != KeyCode.ENTER && e.getCode() != KeyCode.SPACE) return;
            action.run();
            e.consume();
        });
    }

    /** Lays the grid's visible children out in equal columns: as many as fit, up to {@code most}. */
    static void responsive(GridPane grid, double minColumnWidth, int most) {
        grid.widthProperty().addListener((obs, was, now) -> layoutColumns(grid, minColumnWidth, most));
        for (Node child : grid.getChildren()) {
            child.managedProperty().addListener((obs, was, now) -> layoutColumns(grid, minColumnWidth, most));
        }
        layoutColumns(grid, minColumnWidth, most);
    }

    private static void layoutColumns(GridPane grid, double minColumnWidth, int most) {
        List<Node> shown = grid.getChildren().stream().filter(Node::isManaged).toList();
        int fits = grid.getWidth() <= 0 ? most
            : (int) ((grid.getWidth() + grid.getHgap()) / (minColumnWidth + grid.getHgap()));
        int columns = Math.max(1, Math.min(Math.min(most, fits), shown.size()));
        if (columns == 3 && shown.size() == 4) columns = 2; // never leave one card alone on a row
        for (int i = 0; i < shown.size(); i++) GridPane.setConstraints(shown.get(i), i % columns, i / columns);
        if (grid.getColumnConstraints().size() == columns) return;
        grid.getColumnConstraints().clear();
        for (int i = 0; i < columns; i++) {
            ColumnConstraints c = new ColumnConstraints();
            c.setPercentWidth(100.0 / columns);
            grid.getColumnConstraints().add(c);
        }
        // The width changes in the middle of a layout pass; ask for another so the new rows get their height.
        Platform.runLater(grid::requestLayout);
    }

    /** A message line takes up space only while it says something. */
    static void hideWhenEmpty(Label message) { message.managedProperty().bind(message.textProperty().isNotEmpty()); }

    /** What an empty table or list says: what's missing, and what to do about it. */
    static VBox emptyState(String title, String hint, Node... actions) {
        VBox box = new VBox(6, label(title, "empty-state-label"));
        if (hint != null) box.getChildren().add(label(hint, "empty-state-hint"));
        box.getChildren().addAll(actions);
        box.setAlignment(Pos.CENTER);
        return box;
    }

    /** One line that needs attention: icon, what happened, why it matters, and actions on the right. */
    static HBox notice(String kind, String title, String body, Node... actions) {
        Label icon = label("warn".equals(kind) ? "!" : "i", "notice-icon", "notice-icon-" + kind);
        VBox text = new VBox(2, wrapped(title, "notice-title"));
        if (body != null && !body.isEmpty()) text.getChildren().add(wrapped(body, "notice-body"));
        HBox.setHgrow(text, Priority.ALWAYS);
        HBox box = new HBox(12, icon, text);
        box.getChildren().addAll(actions);
        for (Node a : actions) if (a instanceof Region r) r.setMinWidth(Region.USE_PREF_SIZE);
        box.setAlignment(Pos.CENTER_LEFT);
        box.getStyleClass().addAll("notice", "notice-" + kind);
        return box;
    }

    /**
     * A labelled bar: name on the left, value and a faint detail on the right, bar underneath.
     * Used for categories, merchants, savings goals and debts.
     *
     * @param fillStyle extra style for the bar (e.g. "bar-fill-over"), or null
     */
    static VBox barRow(String name, String value, String detail, double ratio, String fillStyle) {
        Label nameLabel = label(name, "bar-name");
        Label valueLabel = label(value, "bar-amount");
        valueLabel.setMinWidth(Region.USE_PREF_SIZE);
        HBox top = new HBox(8, nameLabel, spacer(), valueLabel);
        if (detail != null) {
            Label d = label(detail, "bar-share");
            d.setMinWidth(Region.USE_PREF_SIZE);
            top.getChildren().add(d);
        }
        top.setAlignment(Pos.BASELINE_LEFT);

        Region fill = new Region();
        fill.getStyleClass().add("bar-fill");
        if (fillStyle != null) fill.getStyleClass().add(fillStyle);
        StackPane track = new StackPane(fill);
        track.getStyleClass().add("bar-track");
        StackPane.setAlignment(fill, Pos.CENTER_LEFT);
        double shown = ratio < 0 ? 0 : Math.max(0.01, Math.min(1, ratio));
        fill.maxWidthProperty().bind(track.widthProperty().multiply(shown));
        fill.prefWidthProperty().bind(fill.maxWidthProperty());

        VBox row = new VBox(5, top, track);
        row.getStyleClass().add("bar-row");
        return row;
    }
}
