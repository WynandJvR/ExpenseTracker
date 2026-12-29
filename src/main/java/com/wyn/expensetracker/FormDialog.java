package com.wyn.expensetracker;

import javafx.event.ActionEvent;
import javafx.scene.Node;
import javafx.scene.control.ButtonBar.ButtonData;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Control;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import javafx.util.StringConverter;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Every form in the app: labelled fields, one main button, Enter to save, Esc to cancel, and
 * problems shown inside the form so nothing the user typed is lost.
 */
final class FormDialog {
    private final Dialog<ButtonType> dialog = new Dialog<>();
    private final VBox body = new VBox(14);
    private final Label error = Ui.wrapped("", "error-label", "error-message");
    private final javafx.scene.control.Button submitButton;
    private Supplier<String> onSubmit = () -> null;

    FormDialog(Window owner, String title, String submitText) {
        if (owner != null) dialog.initOwner(owner);
        dialog.setTitle(title);
        dialog.setHeaderText(title);
        dialog.setGraphic(null);

        ButtonType submit = new ButtonType(submitText, ButtonData.OK_DONE);
        DialogPane pane = dialog.getDialogPane();
        UIUtils.applyStylesheet(pane);
        pane.getButtonTypes().addAll(submit, ButtonType.CANCEL);
        pane.setPrefWidth(480);
        pane.setContent(new VBox(12, body, error));
        Ui.show(error, false);
        submitButton = (javafx.scene.control.Button) pane.lookupButton(submit);
        submitButton.addEventFilter(ActionEvent.ACTION, e -> {
            String problem = dateProblem();
            if (problem == null) problem = onSubmit.get();
            if (problem == null) return;
            error.setText(problem);
            Ui.show(error, true);
            pane.getScene().getWindow().sizeToScene();
            e.consume();
        });
    }

    /** Shows 5 Mar 2026, which can't be mistaken for 3 May, and reads the usual ways to type a date (day first). */
    static final class DateText extends StringConverter<LocalDate> {
        private static final List<DateTimeFormatter> TYPED = Stream.of("d MMM uuuu", "d MMMM uuuu", "d/M/uuuu", "d-M-uuuu", "d.M.uuuu",
                "uuuu-M-d", "uuuu/M/d", "d MMM uu", "d/M/uu", "d-M-uu", "d.M.uu")
            .map(p -> new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(p).toFormatter(Locale.ENGLISH)
                .withResolverStyle(ResolverStyle.STRICT)).toList();

        /** What was typed that isn't a date. The field has gone back to its old date by itself, so the form must say so. */
        private String unread;

        @Override public String toString(LocalDate date) { return date == null ? "" : TYPED.get(0).format(date); }

        @Override public LocalDate fromString(String text) {
            unread = null;
            if (text == null || text.isBlank()) return null;
            for (DateTimeFormatter format : TYPED) {
                try {
                    return LocalDate.parse(text.trim(), format);
                } catch (DateTimeParseException e) {
                    // try the next one
                }
            }
            unread = text.trim();
            throw new DateTimeParseException("Not a date", text, 0);
        }

        /** The problem to show, once; null if everything typed was read. */
        String problem() {
            if (unread == null) return null;
            String problem = "“" + unread + "” isn't a date that can be read. Check the date, or type it like 5 Mar 2026.";
            unread = null;
            return problem;
        }
    }

    /** Problems the date fields ran into, one per form. */
    private String dateProblem() {
        String problem = null;
        for (Node n : body.lookupAll(".date-picker")) {
            if (n instanceof DatePicker p && p.getConverter() instanceof DateText text) {
                String found = text.problem();
                if (problem == null) problem = found;
            }
        }
        return problem;
    }

    /** A field with its label above it. */
    static VBox field(String label, Node input) {
        if (input instanceof ComboBox<?> || input instanceof DatePicker) ((Control) input).setMaxWidth(Double.MAX_VALUE);
        if (input instanceof DatePicker picker) {
            DateText text = new DateText();
            picker.setConverter(text);
            picker.valueProperty().addListener((obs, was, now) -> text.unread = null);
        }
        Label l = Ui.label(label, "form-label");
        l.setLabelFor(input);
        VBox box = new VBox(5, l, input);
        HBox.setHgrow(box, Priority.ALWAYS);
        box.setMaxWidth(Double.MAX_VALUE);
        box.setPrefWidth(200);
        return box;
    }

    FormDialog add(Node... nodes) {
        body.getChildren().addAll(nodes);
        return this;
    }

    /** Fields side by side, sharing the width equally. */
    FormDialog row(Node... fields) { return add(new HBox(12, fields)); }

    FormDialog note(String text) { return add(Ui.wrapped(text, "muted-text")); }

    /** For a question that comes up by itself: Enter, meant for whatever the user was typing, mustn't answer it. */
    FormDialog withoutEnter() {
        submitButton.setDefaultButton(false);
        return this;
    }

    FormDialog width(double w) {
        dialog.getDialogPane().setPrefWidth(w);
        return this;
    }

    /** Runs when the main button is pressed: return what's wrong to keep the form open, or null to close it. */
    FormDialog onSubmit(Supplier<String> action) {
        onSubmit = action;
        return this;
    }

    void close() {
        dialog.setResult(ButtonType.CANCEL);
        dialog.close();
    }

    DialogPane pane() { return dialog.getDialogPane(); }

    void show(Node focus) {
        if (focus != null) dialog.setOnShown(e -> javafx.application.Platform.runLater(focus::requestFocus));
        dialog.showAndWait();
    }
}
