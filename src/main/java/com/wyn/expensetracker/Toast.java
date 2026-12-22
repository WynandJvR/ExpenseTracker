package com.wyn.expensetracker;

import javafx.animation.FadeTransition;
import javafx.animation.PauseTransition;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.util.Duration;

/**
 * A lightweight, app-wide confirmation shown at the bottom of the content area, optionally with
 * one action such as Undo. Errors stay inline, next to what caused them.
 */
public final class Toast {

    private static final Duration READ_TIME = Duration.seconds(3);
    /** Longer when there's something to click. */
    private static final Duration ACTION_TIME = Duration.seconds(7);

    private static HBox box;
    private static Label label;
    private static Button action;
    private static PauseTransition hold;
    private static FadeTransition fade;

    private Toast() {}

    /** Installs the toast overlay into the given StackPane. Call once after the main view loads. */
    public static void init(StackPane host) {
        if (host == null) return;
        label = new Label();
        action = new Button();
        action.getStyleClass().add("toast-action");
        action.setFocusTraversable(false);
        box = new HBox(14, label, action);
        box.setAlignment(Pos.CENTER);
        box.getStyleClass().add("toast");
        box.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        Ui.show(box, false);
        StackPane.setAlignment(box, Pos.BOTTOM_CENTER);
        StackPane.setMargin(box, new Insets(0, 0, 28, 0));
        host.getChildren().add(box);
        hold = new PauseTransition();
        hold.setOnFinished(e -> hide());
    }

    /**
     * Shows {@code message} as a fading toast.
     * @return true if displayed, false if no overlay is installed (caller should fall back to inline messaging).
     */
    public static boolean show(String message) { return show(message, null, null); }

    public static boolean show(String message, String actionText, Runnable onAction) {
        if (box == null) return false;
        label.setText(message);
        Ui.show(action, onAction != null);
        if (onAction != null) {
            action.setText(actionText);
            action.setOnAction(e -> {
                hide();
                onAction.run();
            });
        }
        Ui.show(box, true);
        box.toFront();
        fadeTo(1, Duration.millis(150));
        hold.setDuration(onAction != null ? ACTION_TIME : READ_TIME);
        hold.playFromStart();
        return true;
    }

    /** Takes the message away at once, so its Undo can't act on another profile's data. */
    static void clear() {
        if (box == null) return;
        hold.stop();
        Ui.show(box, false);
    }

    private static void hide() {
        hold.stop();
        fadeTo(0, Duration.millis(300));
    }

    private static void fadeTo(double opacity, Duration time) {
        if (fade != null) fade.stop();
        fade = new FadeTransition(time, box);
        fade.setToValue(opacity);
        if (opacity == 0) fade.setOnFinished(e -> Ui.show(box, false));
        fade.play();
    }
}
