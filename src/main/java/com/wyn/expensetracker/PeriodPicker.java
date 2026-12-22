package com.wyn.expensetracker;

import javafx.beans.property.ObjectProperty;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Popup;

import java.time.Month;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.Locale;
import java.util.function.Predicate;

/** Previous / month / next, with a calendar of months behind the middle button. */
final class PeriodPicker extends HBox {
    private static final DateTimeFormatter TITLE = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);

    private final ObjectProperty<YearMonth> period;
    private final Predicate<YearMonth> hasData;
    private final Button current = Ui.button("", "period-button", this::toggleCalendar);
    private final Button today = Ui.button("Today", "ghost-button", this::showThisMonth);
    private final Popup popup;
    private final Label yearLabel = Ui.label("", "card-title");
    private final GridPane months = new GridPane();
    private int shownYear;

    /** @param hasData months with transactions stand out in the calendar */
    PeriodPicker(ObjectProperty<YearMonth> period, Predicate<YearMonth> hasData) {
        this.period = period;
        this.hasData = hasData;
        getStyleClass().add("period-picker");
        setAlignment(Pos.CENTER_LEFT);

        Button previous = Ui.button("‹", "period-arrow", () -> step(-1));
        Button next = Ui.button("›", "period-arrow", () -> step(1));
        previous.setAccessibleText("Previous month");
        next.setAccessibleText("Next month");
        HoverTip.install(previous, "Previous month (" + Shortcuts.alt("←") + ")");
        HoverTip.install(next, "Next month (" + Shortcuts.alt("→") + ")");
        HoverTip.install(today, "Back to the current month");
        getChildren().addAll(previous, current, next, today);

        months.setHgap(4);
        months.setVgap(4);
        HBox year = new HBox(8, Ui.button("‹", "period-arrow", () -> showYear(shownYear - 1)), Ui.spacer(), yearLabel,
            Ui.spacer(), Ui.button("›", "period-arrow", () -> showYear(shownYear + 1)));
        year.setAlignment(Pos.CENTER);
        popup = UIUtils.popup(new VBox(8, year, months));

        period.addListener((obs, was, now) -> update());
        update();
    }

    void step(int by) { period.set(period.get().plusMonths(by)); }

    private void showThisMonth() { period.set(YearMonth.now()); }

    private void update() {
        current.setText(period.get().format(TITLE) + "  ▾");
        // Keeps its space when hidden, so the toolbar doesn't jump while stepping through months.
        today.setVisible(!period.get().equals(YearMonth.now()));
    }

    private void toggleCalendar() {
        if (popup.isShowing()) {
            popup.hide();
            return;
        }
        showYear(period.get().getYear());
        UIUtils.showBelow(popup, current);
    }

    private void showYear(int year) {
        shownYear = year;
        yearLabel.setText(String.valueOf(year));
        months.getChildren().clear();
        for (Month m : Month.values()) {
            YearMonth ym = YearMonth.of(year, m);
            Button b = Ui.button(m.getDisplayName(TextStyle.SHORT, Locale.ENGLISH), "month-cell", () -> {
                popup.hide();
                period.set(ym);
            });
            if (hasData.test(ym)) b.getStyleClass().add("month-cell-data");
            if (ym.equals(period.get())) b.getStyleClass().add("month-cell-selected");
            months.add(b, (m.getValue() - 1) % 3, (m.getValue() - 1) / 3);
        }
    }
}
