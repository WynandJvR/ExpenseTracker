package com.wyn.expensetracker;

import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** One month as a calendar: what was spent and came in on each day, and the bills still to come. */
public class CashFlowCalendarView extends VBox {
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH);
    private static final int MAX_LISTED = 8;

    private final SharedState state;

    /** What happened on a day, and what is still expected on it. */
    record Day(List<Expense> happened, List<Expense> due, double spent, double in, double dueOut, double dueIn) {}

    public CashFlowCalendarView(SharedState state) {
        this.state = state;
        YearMonth month = state.getSelectedYearMonth();
        Map<Integer, Day> days = days(month);
        double busiest = days.values().stream().mapToDouble(Day::spent).max().orElse(0);
        double dueOut = days.values().stream().mapToDouble(Day::dueOut).sum();

        GridPane grid = new GridPane();
        grid.setHgap(4);
        grid.setVgap(4);
        for (DayOfWeek d : DayOfWeek.values()) {
            ColumnConstraints c = new ColumnConstraints();
            c.setPercentWidth(100.0 / 7);
            grid.getColumnConstraints().add(c);
            Label name = Ui.label(d.getDisplayName(TextStyle.SHORT, Locale.ENGLISH), "cal-weekday");
            grid.add(name, d.getValue() - 1, 0);
        }
        int before = month.atDay(1).getDayOfWeek().getValue() - 1; // Monday first
        for (int day = 1; day <= month.lengthOfMonth(); day++) {
            int cell = before + day - 1;
            grid.add(cell(month.atDay(day), days.get(day), busiest), cell % 7, 1 + cell / 7);
        }

        Label title = Ui.label(month.format(MONTH), "card-title");
        Label summary = Ui.label(dueOut > 0.005 ? "Still to come: " + about(dueOut) + " in bills" : "Click a day for its transactions", "muted-text");
        HBox top = new HBox(8, title, Ui.spacer(), summary);
        top.setAlignment(Pos.CENTER_LEFT);
        setSpacing(12);
        getStyleClass().add("card");
        getChildren().addAll(top, grid);
    }

    /** By day of the month. Past days are what the transactions say; bills are only listed from where those end. */
    Map<Integer, Day> days(YearMonth month) {
        LocalDate today = LocalDate.now(), known = state.knownUntil();
        Map<Integer, List<Expense>> happened = new HashMap<>(), due = new HashMap<>();
        for (Expense e : state.expensesInMonth(month)) {
            if (e.isExcluded() || state.isPaidByImport(e)) continue;
            boolean planned = e.getRecurringId() != null && e.getDate().isAfter(today);
            if (!planned) happened.computeIfAbsent(e.getDate().getDayOfMonth(), k -> new ArrayList<>()).add(e);
        }
        LocalDate from = month.atDay(1).isAfter(today) ? month.atDay(1) : today.plusDays(1), to = month.atEndOfMonth();
        List<Expense> coming = new ArrayList<>();
        if (!from.isAfter(to)) {
            coming.addAll(state.upcomingBills(from, to));
            for (Expense e : state.getManager().getUpcomingRecurring(from, to)) if (SharedState.isIncomeItem(e)) coming.add(e);
        }
        // Between the newest statement and today: bills nobody has seen paid yet.
        LocalDate gap = month.atDay(1).isAfter(known) ? month.atDay(1) : known.plusDays(1), end = to.isAfter(today) ? today : to;
        if (!gap.isAfter(end)) coming.addAll(state.foundBills(gap, end));
        for (Expense e : coming) due.computeIfAbsent(e.getDate().getDayOfMonth(), k -> new ArrayList<>()).add(e);

        Map<Integer, Day> days = new HashMap<>();
        for (int d = 1; d <= month.lengthOfMonth(); d++) {
            List<Expense> was = happened.getOrDefault(d, List.of()), will = due.getOrDefault(d, List.of());
            if (was.isEmpty() && will.isEmpty()) continue;
            days.put(d, new Day(was, will, was.stream().mapToDouble(state::spendContribution).sum(), income(was),
                will.stream().filter(e -> !SharedState.isIncomeItem(e)).mapToDouble(state::toBase).sum(), income(will)));
        }
        return days;
    }

    private double income(List<Expense> items) {
        return items.stream().filter(SharedState::isIncomeItem).mapToDouble(state::toBase).sum();
    }

    private VBox cell(LocalDate date, Day day, double busiest) {
        VBox cell = new VBox(2, Ui.label(String.valueOf(date.getDayOfMonth()), "cal-day-number"));
        cell.getStyleClass().add("cal-day");
        if (date.equals(LocalDate.now())) cell.getStyleClass().add("cal-today");
        if (day == null) return cell;

        if (day.spent() >= 0.5) {
            cell.getChildren().add(amount(about(day.spent()), "cal-out"));
            // The more was spent, the stronger the colour.
            double strength = busiest <= 0 ? 0 : 0.06 + 0.34 * Math.sqrt(day.spent() / busiest);
            cell.setStyle(String.format(Locale.ROOT, "-fx-background-color: rgba(217, 89, 38, %.2f);", strength));
        } else if (day.spent() <= -0.5) {
            cell.getChildren().add(amount("+" + about(-day.spent()), "cal-in"));
        }
        if (day.in() >= 0.5) cell.getChildren().add(amount("+" + about(day.in()), "cal-in"));
        if (day.dueOut() >= 0.5) cell.getChildren().add(amount("Due " + about(day.dueOut()), "cal-due"));
        if (day.dueIn() >= 0.5) cell.getChildren().add(amount("Expected +" + about(day.dueIn()), "cal-due"));

        HoverTip.install(cell, describe(date, day));
        if (!day.happened().isEmpty()) Ui.clickable(cell, () -> DrillDownDialog.show(state, date.format(DAY), day.happened()));
        return cell;
    }

    private String describe(LocalDate date, Day day) {
        List<Expense> all = new ArrayList<>(day.happened());
        all.sort(Comparator.comparingDouble(state::toBase).reversed());
        List<String> lines = new ArrayList<>(List.of(date.format(DAY)));
        for (Expense e : all.subList(0, Math.min(MAX_LISTED, all.size()))) lines.add(line(e, ""));
        if (all.size() > MAX_LISTED) lines.add("and " + (all.size() - MAX_LISTED) + " more");
        for (Expense e : day.due()) lines.add(line(e, "Due: "));
        return String.join("\n", lines);
    }

    private String line(Expense e, String before) {
        return before + state.title(e) + "  " + (e.isRefund() || SharedState.isIncomeItem(e) ? "+" : "") + UIUtils.fmt(state.toBase(e), state.getCurrencySymbol());
    }

    private static Label amount(String text, String style) {
        Label l = Ui.label(text, "cal-amount", style);
        l.setMinWidth(Region.USE_PREF_SIZE);
        return l;
    }

    private String about(double amount) { return UIUtils.fmt(Math.rint(amount), state.getCurrencySymbol()).replaceFirst("[.,]00$", ""); }
}
