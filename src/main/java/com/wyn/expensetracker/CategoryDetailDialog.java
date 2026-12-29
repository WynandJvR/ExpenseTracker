package com.wyn.expensetracker;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.chart.BarChart;
import javafx.scene.chart.CategoryAxis;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.stage.Stage;

import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Everything about one spending category: what it cost in the chosen period, over the last year and
 * all time, how it moves month to month, and which shops and people make it up. Opened by clicking
 * a category on the Overview.
 */
public final class CategoryDetailDialog {

    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMM yy", Locale.ENGLISH);

    private static final int MAX_PLACES = 10;

    private CategoryDetailDialog() {}

    /** A shop or person, and what was paid to them. */
    record Place(String name, List<Expense> rows, double total) {}

    /** Totals for one category, computed with the same rules as the Overview. */
    static final class Summary {
        final Map<YearMonth, Double> byMonth = new TreeMap<>();
        final List<Place> places = new ArrayList<>(); // the largest first
        double allTime;

        double month(YearMonth ym) { return byMonth.getOrDefault(ym, 0.0); }

        double lastTwelve(YearMonth end) {
            double sum = 0;
            for (int i = 0; i < 12; i++) sum += month(end.minusMonths(i));
            return sum;
        }

        /** Average over the months in the last year that had any spending in this category. */
        double monthlyAverage(YearMonth end) {
            int months = 0;
            for (int i = 0; i < 12; i++) if (month(end.minusMonths(i)) > 0) months++;
            return months == 0 ? 0 : lastTwelve(end) / months;
        }
    }

    static Summary summarize(SharedState state, String category) { return summarize(state, category, Period.ALL); }

    /** @param places the dates to list the shops and people for */
    static Summary summarize(SharedState state, String category, Period places) {
        Summary s = new Summary();
        Set<YearMonth> months = new TreeSet<>();
        for (Expense e : state.getExpenseList()) months.add(YearMonth.from(e.getDate()));
        for (YearMonth ym : months) {
            double v = state.spendByCategory(state.expensesInMonth(ym)).getOrDefault(category, 0.0);
            if (v != 0) s.byMonth.put(ym, v);
            s.allTime += v;
        }
        List<Expense> items = state.itemsIn(places).stream().filter(e -> category.equals(e.getCategory()))
            .filter(e -> state.countsAsSpend(e) || SharedState.isRefundCredit(e)).toList();
        for (Shop shop : Shop.group(items)) {
            s.places.add(new Place(state.title(shop.latest()), shop.rows(), shop.rows().stream().mapToDouble(state::spendContribution).sum()));
        }
        s.places.sort(Comparator.comparingDouble(Place::total).reversed());
        return s;
    }

    public static void show(SharedState state, String category, Period period, Runnable seeTransactions) {
        Stage stage = new Stage();
        stage.initOwner(state.getStage());
        stage.initModality(Modality.WINDOW_MODAL);
        stage.setTitle(category);
        Scene scene = new Scene(build(state, category, period, () -> {
            stage.close();
            if (seeTransactions != null) seeTransactions.run();
        }, stage::close), 820, 760);
        try {
            scene.getStylesheets().add(CategoryDetailDialog.class.getResource("/styles.css").toExternalForm());
        } catch (Exception ignored) {
            // stylesheet missing: the dialog still works unstyled
        }
        scene.setOnKeyPressed(e -> {
            if (e.getCode() == javafx.scene.input.KeyCode.ESCAPE) stage.close();
        });
        stage.setScene(scene);
        stage.show();
    }

    /** The dialog's content, separate from the window so it can also be rendered offscreen. */
    static javafx.scene.Parent build(SharedState state, String category, Period period,
                                     Runnable seeTransactions, Runnable close) {
        Summary s = summarize(state, category, period);
        String sym = state.getCurrencySymbol();
        YearMonth end = period.lastMonth(YearMonth.now());
        double inPeriod = state.spendByCategory(state.itemsIn(period)).getOrDefault(category, 0.0);
        int payments = s.places.stream().mapToInt(m -> m.rows().size()).sum();

        Label title = new Label(category);
        title.getStyleClass().add("view-title");
        Label subtitle = new Label("Spending after refunds. Transfers between your own accounts aren't included.");
        subtitle.getStyleClass().add("view-subtitle");

        GridPane kpis = new GridPane();
        kpis.setHgap(12);
        for (int i = 0; i < 4; i++) {
            ColumnConstraints c = new ColumnConstraints();
            c.setPercentWidth(25);
            kpis.getColumnConstraints().add(c);
        }
        kpis.add(kpi(period.toString(), UIUtils.fmt(inPeriod, sym), payments + (payments == 1 ? " payment" : " payments")), 0, 0);
        kpis.add(kpi("Last 12 months", UIUtils.fmt(s.lastTwelve(end), sym), "up to " + end.format(MONTH)), 1, 0);
        kpis.add(kpi("Monthly average", UIUtils.fmt(s.monthlyAverage(end), sym), "over the last 12, when used"), 2, 0);
        kpis.add(kpi("All time", UIUtils.fmt(s.allTime, sym), "everything imported"), 3, 0);

        // Month by month, last 12 months
        CategoryAxis x = new CategoryAxis();
        NumberAxis y = new NumberAxis();
        y.setMinorTickVisible(false);
        y.setTickLabelFormatter(new javafx.util.StringConverter<>() {
            @Override public String toString(Number n) {
                double v = n.doubleValue();
                return compactAmount(v);
            }
            @Override public Number fromString(String t) { return 0; }
        });
        BarChart<String, Number> chart = new BarChart<>(x, y);
        chart.setLegendVisible(false);
        chart.setAnimated(false);
        chart.setPrefHeight(240);
        chart.getStyleClass().add("trend-chart");
        XYChart.Series<String, Number> series = new XYChart.Series<>();
        series.setName(category);
        for (int i = 11; i >= 0; i--) {
            YearMonth ym = end.minusMonths(i);
            series.getData().add(new XYChart.Data<>(ym.format(MONTH), s.month(ym)));
        }
        chart.getData().add(series);
        ChartHover.install(chart, v -> UIUtils.fmt(v, sym));
        VBox chartCard = card("Month by month", chart);

        // Where it went: the largest shops and people
        VBox merchantRows = new VBox(8);
        List<Place> top = s.places;
        double max = top.isEmpty() ? 1 : Math.max(top.get(0).total(), 0.01);
        double sumAll = top.stream().mapToDouble(m -> Math.max(0, m.total())).sum();
        for (Place m : top.subList(0, Math.min(MAX_PLACES, top.size()))) {
            int count = m.rows().size();
            VBox row = Ui.barRow(m.name(), UIUtils.fmt(m.total(), sym),
                m.total() > 0 ? String.format("%.0f%%", m.total() / sumAll * 100) : "", m.total() / max, null);
            row.getChildren().add(Ui.label(count == 1 ? "1 payment" : count + " payments", "bar-note"));
            Ui.clickable(row, () -> DrillDownDialog.show(state, m.name(), m.rows()));
            merchantRows.getChildren().add(row);
        }
        if (top.isEmpty()) {
            merchantRows.getChildren().add(Ui.label("No spending in this category on these dates.", "empty-state-hint"));
        } else if (top.size() > MAX_PLACES) {
            merchantRows.getChildren().add(Ui.label("+" + (top.size() - MAX_PLACES) + " more places", "faint-text"));
        }
        VBox merchantsCard = card("Where it went · " + period, merchantRows);

        Button see = new Button("See these transactions");
        see.getStyleClass().add("accent-button");
        see.setOnAction(e -> seeTransactions.run());
        Button closeButton = new Button("Close");
        closeButton.getStyleClass().add("ghost-button");
        closeButton.setOnAction(e -> close.run());
        Region grow = new Region();
        HBox.setHgrow(grow, Priority.ALWAYS);
        HBox buttons = new HBox(10, grow, closeButton, see);
        buttons.setAlignment(Pos.CENTER_RIGHT);

        VBox content = new VBox(16, new VBox(4, title, subtitle), kpis, chartCard, merchantsCard, buttons);
        content.setPadding(new Insets(24, 26, 22, 26));
        content.getStyleClass().add("content-view");
        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        scroll.getStyleClass().add("scroll-pane");

        scroll.getStyleClass().add("root-pane");
        return scroll;
    }

    /** Axis labels: "3.5k" rather than a rounded "4k" that repeats. */
    static String compactAmount(double v) {
        double a = Math.abs(v);
        if (a >= 1_000_000) return trim(v / 1_000_000) + "m";
        if (a >= 1_000) return trim(v / 1_000) + "k";
        return String.format("%.0f", v);
    }

    private static String trim(double v) {
        String s = String.format(Locale.ROOT, "%.1f", v);
        return s.endsWith(".0") ? s.substring(0, s.length() - 2) : s;
    }

    private static VBox kpi(String label, String value, String sub) {
        Label l = new Label(label);
        l.getStyleClass().add("kpi-label");
        Label v = new Label(value);
        v.getStyleClass().add("kpi-value");
        Label s = new Label(sub);
        s.getStyleClass().add("kpi-sub");
        VBox box = new VBox(4, l, v, s);
        box.getStyleClass().add("kpi-card");
        box.setMaxWidth(Double.MAX_VALUE);
        return box;
    }

    private static VBox card(String title, javafx.scene.Node body) {
        Label t = new Label(title);
        t.getStyleClass().add("card-title");
        VBox card = new VBox(10, t, body);
        card.getStyleClass().add("card");
        return card;
    }
}
