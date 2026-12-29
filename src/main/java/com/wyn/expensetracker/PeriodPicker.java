package com.wyn.expensetracker;

import javafx.scene.Node;
import javafx.beans.property.ObjectProperty;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.DatePicker;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Popup;
import javafx.stage.Window;

import java.util.List;
import java.time.Month;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.util.Locale;
import java.util.function.Predicate;

/** Previous / period / next. Behind the middle button: the usual periods, a calendar of months, and any two dates. */
final class PeriodPicker extends HBox {
    private final ObjectProperty<Period> period;
    private final Predicate<YearMonth> hasData;
    private final Button previous = Ui.button("‹", "period-arrow", () -> step(-1));
    private final Button next = Ui.button("›", "period-arrow", () -> step(1));
    private final Button current = Ui.button("", "period-button", this::toggleChoices);
    private final Button today = Ui.button("This month", "ghost-button", () -> choose(Period.of(YearMonth.now())));
    private final Popup popup;
    private final VBox presets = new VBox(2);
    private final Button yearButton = Ui.button("", "period-year", () -> choose(Period.year(shownYear())));
    private final GridPane months = new GridPane();
    private int shownYear;

    /** @param hasData months with transactions stand out in the calendar */
    PeriodPicker(ObjectProperty<Period> period, Predicate<YearMonth> hasData) {
        this.period = period;
        this.hasData = hasData;
        getStyleClass().add("period-picker");
        setAlignment(Pos.CENTER_LEFT);

        previous.setAccessibleText("Previous period");
        next.setAccessibleText("Next period");
        HoverTip.install(previous, "Earlier (" + Shortcuts.alt("←") + ")");
        HoverTip.install(next, "Later (" + Shortcuts.alt("→") + ")");
        HoverTip.install(current, "Choose a month, a year or any dates");
        getChildren().addAll(previous, current, next, today);

        months.setHgap(4);
        months.setVgap(4);
        HBox year = new HBox(8, Ui.button("‹", "period-arrow", () -> showYear(shownYear - 1)), Ui.spacer(), yearButton,
            Ui.spacer(), Ui.button("›", "period-arrow", () -> showYear(shownYear + 1)));
        year.setAlignment(Pos.CENTER);
        HoverTip.install(yearButton, "The whole year");
        Region line = new Region();
        line.getStyleClass().add("popover-line");
        HBox choices = new HBox(12, presets, line, new VBox(8, year, months));
        popup = UIUtils.popup(choices);

        period.addListener((obs, was, now) -> update());
        update();
    }

    void step(int by) { period.set(period.get().step(by)); }

    private int shownYear() { return shownYear; }

    private void choose(Period chosen) {
        popup.hide();
        period.set(chosen);
    }

    private void update() {
        Period p = period.get();
        current.setText(p + "  ▾");
        previous.setDisable(!p.canStep());
        next.setDisable(!p.canStep());
        // Keeps its space when hidden, so the toolbar doesn't jump while stepping through months.
        today.setVisible(!p.equals(Period.of(YearMonth.now())));
    }

    private void toggleChoices() {
        if (popup.isShowing()) {
            popup.hide();
            return;
        }
        fill();
        UIUtils.showBelow(popup, current);
    }

    /** What the panel offers right now; the usual periods move along with today. */
    void fill() {
        YearMonth now = YearMonth.now();
        presets.getChildren().setAll(
            preset("This month", Period.of(now)),
            preset("Last month", Period.of(now.minusMonths(1))),
            preset("Last 3 months", Period.months(now.minusMonths(2), now)),
            preset("Last 12 months", Period.months(now.minusMonths(11), now)),
            preset("This year", Period.year(now.getYear())),
            preset("Last year", Period.year(now.getYear() - 1)),
            preset("All time", Period.ALL));
        // In December, this year is also the last 12 months.
        List<Node> selected = presets.getChildren().stream().filter(b -> b.getStyleClass().contains("period-preset-selected")).toList();
        if (selected.size() > 1) selected.get(0).getStyleClass().remove("period-preset-selected");
        Button dates = Ui.button("Choose dates…", "period-preset", this::askDates);
        dates.setMaxWidth(Double.MAX_VALUE);
        presets.getChildren().add(dates);
        showYear(period.get().lastMonth(now).getYear());
    }

    private Button preset(String name, Period p) {
        Button b = Ui.button(name, "period-preset", () -> choose(p));
        b.setMaxWidth(Double.MAX_VALUE);
        if (p.equals(period.get())) b.getStyleClass().add("period-preset-selected");
        return b;
    }

    private void showYear(int year) {
        shownYear = year;
        yearButton.setText(String.valueOf(year));
        months.getChildren().clear();
        for (Month m : Month.values()) {
            YearMonth ym = YearMonth.of(year, m);
            Button b = Ui.button(m.getDisplayName(TextStyle.SHORT, Locale.ENGLISH), "month-cell", () -> choose(Period.of(ym)));
            if (hasData.test(ym)) b.getStyleClass().add("month-cell-data");
            if (!period.get().isAll() && period.get().contains(ym)) b.getStyleClass().add("month-cell-selected");
            months.add(b, (m.getValue() - 1) % 3, (m.getValue() - 1) / 3);
        }
    }

    private void askDates() {
        Window owner = getScene() == null ? null : getScene().getWindow();
        popup.hide();
        DatePicker from = new DatePicker(period.get().from()), to = new DatePicker(period.get().to());
        new FormDialog(owner, "Choose dates", "Show")
            .row(FormDialog.field("From", from), FormDialog.field("To", to))
            .note("Leave one empty for no limit on that side.")
            .onSubmit(() -> {
                period.set(new Period(from.getValue(), to.getValue()));
                return null;
            })
            .show(from);
    }
}
