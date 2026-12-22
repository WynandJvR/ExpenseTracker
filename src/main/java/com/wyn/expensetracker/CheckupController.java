package com.wyn.expensetracker;

import javafx.fxml.FXML;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

/** The Check-up screen: repeating payments you may have forgotten, and transactions that look wrong. */
public class CheckupController {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH);
    /** Unusual transactions shown before "Show more". */
    private static final int FIRST_UNUSUAL = 8;

    @FXML private VBox emptyBox;
    @FXML private VBox contentBox;
    @FXML private Label totalLabel;
    @FXML private VBox repeatingBox;
    @FXML private Label unusualHint;
    @FXML private VBox unusualBox;

    private SharedState state;
    private TransactionActions actions;
    private Runnable onGoToImport = () -> {};
    /** Groups the user opened; they stay open while decisions redraw the screen. */
    private final Set<Checkup.Status> opened = new HashSet<>();
    private boolean showAllUnusual = false;

    public void init(SharedState state) {
        this.state = state;
        actions = new TransactionActions(state);
        opened.clear();
        showAllUnusual = false;
        emptyBox.getChildren().setAll(Ui.emptyState("Nothing to check yet",
            "Import a few months of statements and repeating payments show up here.",
            Ui.button("Import statements", "accent-button", () -> onGoToImport.run())));
    }

    public void setOnGoToImport(Runnable goToImport) { onGoToImport = goToImport; }

    public void refresh() {
        boolean empty = state.getExpenseList().isEmpty();
        Ui.show(emptyBox, empty);
        Ui.show(contentBox, !empty);
        if (empty) return;
        Checkup checkup = state.getCheckup();
        showRepeating(checkup);
        showUnusual(checkup);
    }

    // ======================== REPEATING PAYMENTS ========================

    private void showRepeating(Checkup checkup) {
        List<Checkup.Item> paying = checkup.repeating().stream().filter(i -> i.payment().active()
            && i.status() != Checkup.Status.HIDDEN).toList();
        double perYear = paying.stream().mapToDouble(i -> i.payment().perYear()).sum();
        totalLabel.setText(paying.isEmpty() ? "" : paying.size() + " active · " + fmt(perYear / 12) + " a month · "
            + fmt(perYear) + " a year");

        repeatingBox.getChildren().clear();
        group(checkup, Checkup.Status.STILL_CHARGING, "Still charging you", "You were going to cancel these.", true);
        group(checkup, Checkup.Status.REVIEW, "Do you know these?",
            "They keep coming back but you haven't confirmed them, most expensive first.", true);
        group(checkup, Checkup.Status.CANCELLING, "Being cancelled", "You'll be told if one charges again.", true);
        if (checkup.with(Checkup.Status.STILL_CHARGING).isEmpty() && checkup.with(Checkup.Status.REVIEW).isEmpty()) {
            repeatingBox.getChildren().add(0, Ui.label(checkup.repeating().isEmpty()
                ? "Nothing repeats yet. A payment has to come back at least once to be spotted."
                : "You've confirmed every repeating payment.", "muted-text"));
        }
        group(checkup, Checkup.Status.KNOWN, "Ones you know", null, false);
        group(checkup, Checkup.Status.STOPPED, "Stopped", null, false);
        group(checkup, Checkup.Status.HIDDEN, "Not subscriptions", null, false);
    }

    private void group(Checkup checkup, Checkup.Status status, String title, String hint, boolean alwaysOpen) {
        List<Checkup.Item> items = checkup.with(status);
        if (items.isEmpty()) return;
        boolean open = alwaysOpen || opened.contains(status);
        VBox box = new VBox(4);
        if (alwaysOpen) {
            box.getChildren().add(Ui.label(title, "group-title"));
            box.getChildren().add(Ui.wrapped(hint, "faint-text"));
        } else {
            box.getChildren().add(Ui.button((open ? "▾  " : "▸  ") + title + " (" + items.size() + ")", "disclosure", () -> {
                if (!opened.remove(status)) opened.add(status);
                refresh();
            }));
        }
        if (open) for (Checkup.Item item : items) box.getChildren().add(paymentRow(item));
        repeatingBox.getChildren().add(box);
    }

    private Node paymentRow(Checkup.Item item) {
        Subscription s = item.payment();
        VBox cost = new VBox(1, Ui.label((s.varies() ? "about " : "") + fmt(s.price()), "list-row-amount"),
            Ui.label(item.status() == Checkup.Status.STOPPED ? fmt(total(s)) + " in total" : fmt(s.perYear()) + " a year", "faint-text"));
        cost.setAlignment(Pos.CENTER_RIGHT);

        List<Node> actions = new ArrayList<>();
        switch (item.status()) {
            case REVIEW, STILL_CHARGING -> {
                actions.add(Ui.button("I know it", "secondary-button", () -> keep(s)));
                actions.add(Ui.button(item.status() == Checkup.Status.REVIEW ? "I'll cancel it" : "I'll try again", "secondary-button",
                    () -> decide(s, Checkup.cancelKey(s, LocalDate.now()), "You'll be told if " + s.name() + " charges again")));
            }
            case CANCELLING -> actions.add(Ui.button("Keep it after all", "ghost-button", () -> keep(s)));
            case HIDDEN -> actions.add(Ui.button("Put back", "ghost-button", () -> decide(s, null, "Put back")));
            default -> { }
        }
        if (item.status() == Checkup.Status.REVIEW) {
            MenuItem not = new MenuItem("Not a subscription");
            not.setOnAction(e -> decide(s, Checkup.hideKey(s), "Hidden from this list"));
            MenuButton more = new MenuButton("", null, not);
            more.setAccessibleText("More");
            more.getStyleClass().add("more-button");
            actions.add(more);
        }
        HBox row = row(s.name(), paymentNote(item), item.status() == Checkup.Status.STILL_CHARGING || s.increase() > 0 && s.active(),
            cost, actions);
        Ui.clickable(row, () -> DrillDownDialog.show(state.getStage(), s.name(), newestFirst(s), state.getCurrencySymbol(),
            state.getCurrencyManager()));
        HoverTip.install(row, "Click to see every charge");
        return row;
    }

    private String paymentNote(Checkup.Item item) {
        Subscription s = item.payment();
        LocalDate last = s.latest().getDate();
        if (item.status() == Checkup.Status.STILL_CHARGING) {
            return "Charged on " + last.format(DAY) + ", after you planned to cancel on " + item.cancelledOn().format(DAY);
        }
        if (item.status() == Checkup.Status.STOPPED) {
            return s.frequency().label() + " from " + s.since().format(MONTH) + " to " + last.format(MONTH);
        }
        return s.frequency().label() + " since " + s.since().format(MONTH) + " · last on " + last.format(DAY)
            + (s.increase() <= 0 ? "" : s.increase() < 2 ? String.format(" · up %.0f%% from %s", s.increase() * 100, fmt(s.firstPrice()))
                : " · was " + fmt(s.firstPrice()) + " at first");
    }

    private double total(Subscription s) { return s.charges().stream().mapToDouble(state::toBase).sum(); }

    private static List<Expense> newestFirst(Subscription s) {
        List<Expense> charges = new ArrayList<>(s.charges());
        Collections.reverse(charges);
        return charges;
    }

    /** Confirming a payment tracks it as recurring, so it also shows up in what's coming. */
    private void keep(Subscription s) {
        String problem = RecurringDialog.run(state, List.of(actions.decision(decisionsAbout(s), null),
            new AddExpenseCommand(state.getManager(), RecurringController.templateFrom(s, state.getManager().getExpenses()))), null);
        if (problem != null) Toast.show(problem);
        else state.confirmWithUndo("Added to Recurring, so you'll see it coming");
    }

    /** Replaces the decision about a payment. @param key the new one, or null for none */
    private void decide(Subscription s, String key, String done) {
        report(actions.decide(decisionsAbout(s), key), done);
    }

    private List<String> decisionsAbout(Subscription s) {
        return Checkup.decisionsAbout(s, state.getDismissedAnomalyKeys(), state.getCurrencyManager());
    }

    // ======================== UNUSUAL TRANSACTIONS ========================

    private void showUnusual(Checkup checkup) {
        unusualBox.getChildren().clear();
        List<Expense> toQuery = checkup.toQuery();
        if (!toQuery.isEmpty()) {
            unusualBox.getChildren().add(Ui.label("To query with your bank or the shop", "group-title"));
            for (Expense e : toQuery) {
                unusualBox.getChildren().add(transactionRow(e, "Tagged “" + Checkup.QUERY_TAG + "”", false,
                    List.of(Ui.button("Sorted out", "secondary-button", () -> setQuery(e, false)))));
            }
        }
        List<Anomaly> unusual = checkup.unusual();
        unusualHint.setText(unusual.isEmpty() ? "Nothing odd in the last " + Checkup.UNUSUAL_MONTHS + " months."
            : "From the last " + Checkup.UNUSUAL_MONTHS + " months, newest first.");
        if (!toQuery.isEmpty() && !unusual.isEmpty()) unusualBox.getChildren().add(Ui.label("Does this look right?", "group-title"));

        int shown = showAllUnusual || unusual.size() <= FIRST_UNUSUAL + 2 ? unusual.size() : FIRST_UNUSUAL;
        for (Anomaly a : unusual.subList(0, shown)) {
            Expense e = a.getExpense();
            unusualBox.getChildren().add(transactionRow(e, a.getReason(), a.getSeverity() > 0.6, List.of(
                Ui.button("It's fine", "secondary-button", () -> report(actions.decide(List.of(), a.getDismissKey()), "Marked as fine")),
                Ui.button("Query it", "secondary-button", () -> setQuery(e, true)))));
        }
        if (shown < unusual.size()) {
            unusualBox.getChildren().add(Ui.button("Show " + (unusual.size() - shown) + " more", "ghost-button", () -> {
                showAllUnusual = true;
                refresh();
            }));
        }
    }

    private Node transactionRow(Expense e, String reason, boolean strong, List<Button> actions) {
        String name = e.getDescription() == null || e.getDescription().isBlank() ? e.getCategory() : e.getDescription();
        VBox amount = new VBox(1, Ui.label(CurrencyManager.fmt(e.getAmount(),
            state.getCurrencyManager().resolveExpenseCurrency(e)), "list-row-amount"), Ui.label(e.getDate().format(DAY), "faint-text"));
        amount.setAlignment(Pos.CENTER_RIGHT);
        return row(name, reason, strong, amount, actions);
    }

    private void setQuery(Expense e, boolean query) {
        Set<String> tag = Set.of(Checkup.QUERY_TAG);
        if (query) {
            report(actions.changeTags(List.of(e), tag, Set.of()), "Tagged “" + Checkup.QUERY_TAG + "”");
            return;
        }
        // Sorted out also means it needn't be flagged as unusual again.
        String key = unusualKey(e);
        report(actions.changeTags(List.of(e), Set.of(), tag, key == null ? null : actions.decision(List.of(), key)), "Sorted out");
    }

    private String unusualKey(Expense e) {
        List<Expense> ledger = state.getManager().getExpenses();
        return UnusualFinder.find(ledger, SubscriptionFinder.find(ledger, state.getCurrencyManager()), e.getDate(),
                state.getCurrencySymbol(), state.getCurrencyManager(), state.getRecurringCoverage()).stream()
            .filter(a -> a.getExpense() == e).map(Anomaly::getDismissKey).findFirst().orElse(null);
    }

    // ======================== SHARED ========================

    private void report(TransactionActions.Result result, String done) {
        if (!result.ok()) Toast.show(result.error());
        else if (result.changed()) state.confirmWithUndo(done);
    }

    private static HBox row(String title, String note, boolean strong, Node right, List<? extends Node> actions) {
        Label name = Ui.label(title, "list-row-title");
        VBox text = new VBox(1, name, Ui.wrapped(note, "bar-note"));
        if (strong) text.getChildren().get(1).getStyleClass().add("note-strong");
        HBox.setHgrow(text, Priority.ALWAYS);
        text.setMinWidth(120);
        HBox row = new HBox(12, text, right);
        ((Region) right).setMinWidth(Region.USE_PREF_SIZE);
        for (Node a : actions) {
            ((Region) a).setMinWidth(Region.USE_PREF_SIZE);
            // The row is clickable too; pressing a button in it shouldn't also open the row.
            a.setOnMouseClicked(javafx.event.Event::consume);
        }
        HBox buttons = new HBox(4);
        buttons.getChildren().addAll(actions);
        buttons.setAlignment(Pos.CENTER_RIGHT);
        buttons.setMinWidth(Region.USE_PREF_SIZE);
        if (!actions.isEmpty()) row.getChildren().add(buttons);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("check-row");
        return row;
    }

    private String fmt(double amount) { return UIUtils.fmt(amount, state.getCurrencySymbol()); }
}
