package com.wyn.expensetracker;

import javafx.application.Platform;
import javafx.collections.ObservableList;
import javafx.fxml.FXML;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.stage.Screen;
import javafx.stage.Stage;

import java.io.IOException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/** The app frame: navigation, the period picker, undo/redo, profiles and keyboard shortcuts. */
public class MainController {

    // --- Frame ---
    @FXML private StackPane contentArea;
    @FXML private HBox periodBox;
    @FXML private Button undoButton;
    @FXML private Button redoButton;
    @FXML private Button helpButton;
    @FXML private Button addButton;
    @FXML private MenuButton profileMenu;
    @FXML private Label saveProblemLabel;

    // --- Navigation ---
    @FXML private ToggleButton navDashboard;
    @FXML private ToggleButton navExpenses;
    @FXML private ToggleButton navRecurring;
    @FXML private ToggleButton navImport;
    @FXML private ToggleButton navCheckup;
    @FXML private ToggleButton navAnalytics;
    @FXML private ToggleButton navDebts;
    @FXML private ToggleButton navSettings;

    // --- Screens (fx:include root nodes) and their controllers (<fx:id>Controller) ---
    @FXML private Node dashboard;
    @FXML private Node expenses;
    @FXML private Node recurring;
    @FXML private Node importTab;
    @FXML private Node checkup;
    @FXML private Node analytics;
    @FXML private Node debtsTab;
    @FXML private Node settings;
    @FXML private DashboardController dashboardController;
    @FXML private ExpensesController expensesController;
    @FXML private RecurringController recurringController;
    @FXML private ImportController importTabController;
    @FXML private CheckupController checkupController;
    @FXML private AnalyticsController analyticsController;
    @FXML private DebtController debtsTabController;
    @FXML private SettingsController settingsController;

    /** One screen. It's only redrawn while it's on show; otherwise it's marked stale until opened. */
    private static final class View {
        final String name;
        final ToggleButton nav;
        final Node node;
        final Runnable refresh;
        /** Whether the period picker means anything on this screen. */
        final boolean monthly;
        boolean stale = true;

        View(String name, ToggleButton nav, Node node, Runnable refresh, boolean monthly) {
            this.name = name;
            this.nav = nav;
            this.node = node;
            this.refresh = refresh;
            this.monthly = monthly;
        }

        void refreshIfStale() {
            if (!stale) return;
            stale = false;
            refresh.run();
        }
    }

    private final List<View> views = new ArrayList<>();
    private View current;

    private SharedState state;
    private TransactionActions actions;
    private PeriodPicker periodPicker;
    private boolean refreshing = false;
    // Last non-maximized window bounds, tracked continuously so we can restore a sensible
    // floating size even when the app is closed while maximized.
    private double lastFloatW = Double.NaN, lastFloatH = Double.NaN;
    private double lastFloatX = Double.NaN, lastFloatY = Double.NaN;

    public void initializeData(ExpenseManager manager, FileStorage storage,
                               ObservableList<String> categories, Map<YearMonth, Double> incomes,
                               Stage stage, ProfileManager profileManager) {
        state = new SharedState(manager, storage, categories, incomes, stage, profileManager);
        state.loadProfileData();
        state.setRefreshCallback(this::refreshAll);
        state.setUndoCallback(this::handleUndo);
        actions = new TransactionActions(state);

        setupToolbar();
        setupNavigation();
        updateProfileMenu();
        Toast.init(contentArea);

        // Tooltips declared in the FXML views use the flicker-free hover tips too.
        Parent root = contentArea;
        while (root.getParent() != null) root = root.getParent();
        HoverTip.adopt(root);

        linkScreens();
        initScreens();
        state.periodProperty().addListener((obs, was, now) -> refreshViews());

        navDashboard.setSelected(true);
        refreshAll();
        restoreUIState();
        showLatestMonthWithDataIfEmpty();
        trackWindow(stage);
    }

    /** Links that take the user from one screen to the right place on another. */
    private void linkScreens() {
        Runnable reviewUncategorized = () -> {
            openForAllTime();
            expensesController.showUncategorized();
        };
        dashboardController.setNavigation(reviewUncategorized, () -> navImport.setSelected(true));
        dashboardController.setOnOpenCheckup(() -> navCheckup.setSelected(true));
        dashboardController.setOnOpenDebts(() -> navDebts.setSelected(true));
        recurringController.setOnOpenCheckup(() -> navCheckup.setSelected(true));
        checkupController.setOnGoToImport(() -> navImport.setSelected(true));
        dashboardController.setOnSelectMonth(state::setSelectedYearMonth);
        dashboardController.setOnShowCategory(category -> {
            navExpenses.setSelected(true);
            expensesController.showCategory(category);
        });
        dashboardController.setOnSortPayments(() -> {
            openForAllTime();
            expensesController.showCategory(TransactionClassifier.PAYMENTS);
        });
        dashboardController.setOnShowType(type -> {
            navExpenses.setSelected(true);
            expensesController.showType(type);
        });
        importTabController.setOnReviewUncategorized(reviewUncategorized);
        importTabController.setOnImported(latest -> {
            // Show the newest imported month right away (unless it's in the future).
            if (latest != null && !latest.isAfter(YearMonth.now()) && !state.getPeriod().contains(latest)) state.setSelectedYearMonth(latest);
        });
    }

    /** What the user was looking at before a link opened the transactions of all time; put back when they leave. */
    private Period before;

    private void openForAllTime() {
        Period was = state.getPeriod();
        state.setPeriod(Period.ALL);
        navExpenses.setSelected(true);
        before = was.isAll() ? null : was;
    }

    private void initScreens() {
        dashboardController.init(state);
        expensesController.init(state, actions);
        recurringController.init(state);
        importTabController.init(state);
        checkupController.init(state);
        analyticsController.init(state);
        analyticsController.setOnTabChange(this::showPicker);
        debtsTabController.init(state);
        settingsController.init(state);
    }

    private void setupToolbar() {
        periodPicker = new PeriodPicker(state.periodProperty(), this::hasTransactions);
        periodBox.getChildren().setAll(periodPicker);
        HoverTip.install(undoButton, "Undo (" + Shortcuts.command("Z") + ")");
        HoverTip.install(redoButton, "Redo (" + Shortcuts.redo() + ")");
        HoverTip.install(helpButton, "Keyboard shortcuts (F1)");
        HoverTip.install(addButton, "Add a transaction by hand (" + Shortcuts.command("N") + ")");
    }

    private boolean hasTransactions(YearMonth ym) {
        for (Expense e : state.getExpenseList()) {
            if (YearMonth.from(e.getDate()).equals(ym)) return true;
        }
        return false;
    }

    // ======================== NAVIGATION ========================

    private void setupNavigation() {
        views.add(new View("dashboard", navDashboard, dashboard, dashboardController::refresh, true));
        views.add(new View("expenses", navExpenses, expenses, expensesController::refresh, true));
        views.add(new View("import", navImport, importTab, importTabController::refresh, false));
        views.add(new View("checkup", navCheckup, checkup, checkupController::refresh, false));
        views.add(new View("recurring", navRecurring, recurring, recurringController::refresh, false));
        views.add(new View("analytics", navAnalytics, analytics, analyticsController::refresh, true));
        views.add(new View("debts", navDebts, debtsTab, debtsTabController::refresh, false));
        views.add(new View("settings", navSettings, settings, settingsController::refresh, false));

        ToggleGroup group = new ToggleGroup();
        for (View v : views) {
            v.nav.setToggleGroup(group);
            v.nav.setUserData(v);
        }
        group.selectedToggleProperty().addListener((obs, was, now) -> {
            if (now == null) {
                if (was != null) was.setSelected(true); // clicking the open screen keeps it open
            } else {
                open((View) now.getUserData());
            }
        });
    }

    /** Only where the dates change what is shown. */
    private void showPicker() {
        periodPicker.setVisible(current != null && current.monthly && (!current.name.equals("analytics") || analyticsController.followsDates()));
    }

    private void open(View view) {
        if (before != null && current != view) {
            Period was = before;
            before = null;
            if (state.getPeriod().isAll()) state.setPeriod(was); // unless they chose other dates since
        }
        current = view;
        state.setCurrentViewName(view.name);
        for (View v : views) Ui.show(v.node, v == view);
        showPicker();
        view.refreshIfStale();
        UIUtils.animateViewFadeIn(view.node);
    }

    // ======================== REFRESH ========================

    /** After any change to the data. */
    private void refreshAll() {
        if (refreshing) return;
        refreshing = true;
        try {
            state.syncExpenseList();
            state.syncRecurringList();
            undoButton.setDisable(!state.getManager().canUndo());
            redoButton.setDisable(!state.getManager().canRedo());
            updateSaveProblem();
            int waiting = state.getCheckup().waiting();
            navCheckup.setText(waiting == 0 ? "Check-up" : "Check-up (" + waiting + ")");
            refreshViews();
        } catch (Exception e) {
            System.err.println("Error refreshing: " + e.getMessage());
            e.printStackTrace();
        } finally {
            refreshing = false;
        }
    }

    /** Redraws the open screen now and the others when they're next opened. */
    private void refreshViews() {
        for (View v : views) v.stale = true;
        if (current != null) current.refreshIfStale();
    }

    private void updateSaveProblem() {
        String problem = null;
        if (state.getLastSaveError() != null) {
            problem = "Your last change isn't saved: " + state.getLastSaveError();
        } else if (state.getStorage().isExpenseSaveBlocked()) {
            problem = "Saving is off because your transactions file couldn't be read. Restart the app to try again.";
        }
        saveProblemLabel.setText(problem == null ? "" : problem);
        Ui.show(saveProblemLabel, problem != null);
    }

    /**
     * If the selected month has no real transactions (e.g. the newest statement ends last
     * month), move to the most recent month that has some, so the Overview isn't empty.
     */
    private void showLatestMonthWithDataIfEmpty() {
        LocalDate today = LocalDate.now();
        YearMonth latest = null;
        for (Expense e : state.getManager().getExpenses()) {
            if (e.getRecurringId() != null || e.getDate().isAfter(today)) continue;
            YearMonth ym = YearMonth.from(e.getDate());
            if (ym.equals(state.getSelectedYearMonth())) return;
            if (latest == null || ym.isAfter(latest)) latest = ym;
        }
        state.setSelectedYearMonth(latest);
    }

    // ======================== TOOLBAR ACTIONS ========================

    @FXML
    private void handleAdd() { TransactionDialog.add(state, actions); }

    @FXML
    private void handleUndo() {
        if (!state.getManager().canUndo()) return;
        List<ImportLog> history = new ArrayList<>(state.getImportLogs());
        state.getManager().undo();
        saveAfterUndoRedo("Undone", "Undo", history);
    }

    @FXML
    private void handleRedo() {
        if (!state.getManager().canRedo()) return;
        List<ImportLog> history = new ArrayList<>(state.getImportLogs());
        state.getManager().redo();
        saveAfterUndoRedo("Redone", "Redo", history);
    }

    /**
     * Undo/redo can touch the ledger, per-occurrence overrides and the import history, so persist
     * them all. The view is refreshed even if the save fails — the in-memory state has already
     * changed — and the failure is shown.
     */
    private void saveAfterUndoRedo(String done, String action, List<ImportLog> historyBefore) {
        try {
            state.saveExpenses();
            state.saveRecurringOverrides();
            // Only when this step changed it (undoing or redoing an import).
            if (!historyBefore.equals(state.getImportLogs())) {
                state.getStorage().saveImportLogs(new ArrayList<>(state.getImportLogs()));
            }
            Toast.show(done);
        } catch (Exception ex) {
            String why = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            showError(action + " worked, but couldn't be saved",
                why + "\n\nYour changes are only in memory until a save succeeds.");
        } finally {
            state.invalidateSpendCache();
            refreshAll();
        }
    }

    private void showError(String title, String content) {
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.initOwner(state.getStage());
        alert.setTitle(title);
        alert.setHeaderText(title);
        alert.setContentText(content);
        UIUtils.applyStylesheet(alert.getDialogPane());
        alert.showAndWait();
    }

    // ======================== KEYBOARD SHORTCUTS ========================

    /**
     * True when keyboard focus is somewhere the user types text: a text control, or an
     * editable ComboBox/DatePicker (whose focus owner is the combo itself, not its editor).
     * Undo/redo there must edit the text, not undo ledger changes.
     */
    static boolean isTextInput(Node focused) {
        for (Node n = focused; n != null; n = n.getParent()) {
            if (n instanceof javafx.scene.control.TextInputControl) return true;
            if (n instanceof javafx.scene.control.ComboBoxBase<?> combo && combo.isEditable()) return true;
        }
        return false;
    }

    public void setupKeyboardShortcuts(Scene scene) {
        scene.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            boolean handled = event.getCode() == KeyCode.F1 ? run(this::handleShowShortcuts)
                : event.isShortcutDown() ? handleCommandKey(event, isTextInput(scene.getFocusOwner()))
                : event.isAltDown() && !isTextInput(scene.getFocusOwner()) && handleAltKey(event);
            if (handled) event.consume();
        });
    }

    private static boolean run(Runnable action) {
        action.run();
        return true;
    }

    private boolean handleCommandKey(KeyEvent event, boolean typing) {
        if (event.isShiftDown() && event.getCode() == KeyCode.C) return run(this::showCopyableViewContent);
        switch (event.getCode()) {
            case Z: return !typing && run(event.isShiftDown() ? this::handleRedo : this::handleUndo);
            case Y: return !typing && run(this::handleRedo);
            case N: return run(this::handleAdd);
            case E: return run(expensesController::handleExport);
            case F:
                navExpenses.setSelected(true);
                return run(() -> Platform.runLater(expensesController::focusSearch));
            case SLASH: return run(this::handleShowShortcuts);
            case COMMA: return run(() -> navSettings.setSelected(true));
            default:
                // 1–7 open the screens in sidebar order.
                int n = event.getCode().isDigitKey() ? event.getCode().getName().charAt(0) - '1' : -1;
                return n >= 0 && n < views.size() - 1 && run(() -> views.get(n).nav.setSelected(true));
        }
    }

    private boolean handleAltKey(KeyEvent event) {
        if (!periodPicker.isVisible()) return false;
        return switch (event.getCode()) {
            case LEFT -> run(() -> periodPicker.step(-1));
            case RIGHT -> run(() -> periodPicker.step(1));
            default -> false;
        };
    }

    @FXML
    private void handleShowShortcuts() {
        String[][] shortcuts = {
            {Shortcuts.command("N"), "Add a transaction"},
            {Shortcuts.command("F"), "Search transactions"},
            {Shortcuts.command("Z") + "   " + Shortcuts.redo(), "Undo / redo"},
            {Shortcuts.alt("←") + "   " + Shortcuts.alt("→"), "Earlier / later dates"},
            {Shortcuts.command("1") + " – " + Shortcuts.command("7"), "Open a screen, in sidebar order"},
            {Shortcuts.command(","), "Settings"},
            {Shortcuts.command("E"), "Export to Excel"},
            {Shortcuts.commandShift("C"), "Copy what's on this screen as text"},
            {"Enter", "Edit the selected transaction"},
            {Shortcuts.MAC ? "⌫" : "Delete", "Delete the selected transactions"},
            {"F1", "This list"},
        };
        GridPane grid = new GridPane();
        grid.setHgap(28);
        grid.setVgap(12);
        for (int i = 0; i < shortcuts.length; i++) {
            grid.addRow(i, Ui.label(shortcuts[i][0], "key-hint"), Ui.label(shortcuts[i][1]));
        }
        grid.setAlignment(Pos.CENTER_LEFT);
        showPanel("Keyboard shortcuts", grid);
    }

    /** A read-only dialog with just a Close button. */
    private void showPanel(String title, Node content) {
        Alert dialog = new Alert(Alert.AlertType.NONE, null, ButtonType.CLOSE);
        dialog.initOwner(state.getStage());
        dialog.setTitle(title);
        dialog.setHeaderText(title);
        dialog.getDialogPane().setContent(content);
        UIUtils.applyStylesheet(dialog.getDialogPane());
        dialog.showAndWait();
    }

    private void showCopyableViewContent() {
        String symbol = state.getCurrencySymbol();
        String text = switch (current.name) {
            case "dashboard" -> dashboardController.getSummaryText();
            case "expenses" -> table("Date\tDescription\tCategory\tAmount", expensesController.getTableItems(),
                e -> String.join("\t", e.getDate().toString(), expensesController.shownName(e), e.getCategory(),
                    UIUtils.fmt(e.getAmount(), symbol)));
            case "recurring" -> table("Description\tCategory\tAmount\tRepeats\tStarts\tEnds", state.getRecurringList(),
                r -> String.join("\t", Objects.toString(r.getDescription(), ""), r.getCategory(),
                    UIUtils.fmt(r.getAmount(), symbol), r.getFrequency().toString(), r.getDate().toString(),
                    Objects.toString(r.getEndDate(), "")));
            default -> null;
        };
        if (text == null) {
            Toast.show("There's nothing to copy as text on this screen");
            return;
        }
        TextArea area = new TextArea(text);
        area.setEditable(false);
        area.getStyleClass().add("import-preview");
        area.setPrefSize(700, 450);
        Platform.runLater(() -> {
            area.requestFocus();
            area.selectAll();
        });
        showPanel("Copy as text", area);
    }

    private static <T> String table(String header, List<T> rows, Function<T, String> line) {
        return header + "\n" + rows.stream().map(line).collect(Collectors.joining("\n"));
    }

    // ======================== UI STATE PERSISTENCE ========================

    private void trackWindow(Stage stage) {
        // Track floating (non-maximized) bounds so a session closed while maximized still
        // restores to a usable size rather than snapping to the default.
        stage.widthProperty().addListener((o, ov, nv) -> { if (!stage.isMaximized()) lastFloatW = nv.doubleValue(); });
        stage.heightProperty().addListener((o, ov, nv) -> { if (!stage.isMaximized()) lastFloatH = nv.doubleValue(); });
        stage.xProperty().addListener((o, ov, nv) -> { if (!stage.isMaximized()) lastFloatX = nv.doubleValue(); });
        stage.yProperty().addListener((o, ov, nv) -> { if (!stage.isMaximized()) lastFloatY = nv.doubleValue(); });

        // Restore window size/position once the stage is shown (after the scene sizes it)
        Map<String, String> savedState = state.getStorage().loadUIState();
        stage.setOnShown(e -> applyWindowGeometry(savedState));
        stage.setOnCloseRequest(e -> saveUIState());
    }

    private void saveUIState() {
        try {
            Map<String, String> uiState = new HashMap<>();
            uiState.put("activeView", state.getCurrentViewName());
            uiState.put("analyticsPage", String.valueOf(analyticsController.getSelectedTabIndex()));
            uiState.put("expenseSort", expensesController.getSortState());
            // Persist the last floating bounds (not the maximized ones) so un-maximizing
            // after a restore lands on a real size.
            if (!Double.isNaN(lastFloatW) && !Double.isNaN(lastFloatH)) {
                uiState.put("winW", String.valueOf((int) lastFloatW));
                uiState.put("winH", String.valueOf((int) lastFloatH));
            }
            if (!Double.isNaN(lastFloatX) && !Double.isNaN(lastFloatY)) {
                uiState.put("winX", String.valueOf((int) lastFloatX));
                uiState.put("winY", String.valueOf((int) lastFloatY));
            }
            uiState.put("winMaximized", String.valueOf(state.getStage() != null && state.getStage().isMaximized()));
            state.getStorage().saveUIState(uiState);
        } catch (IOException e) {
            System.err.println("Error saving UI state: " + e.getMessage());
        }
    }

    /** Back to the screen the user left. The month isn't restored: the app opens on the latest one. */
    private void restoreUIState() {
        Map<String, String> uiState = state.getStorage().loadUIState();
        String open = uiState.getOrDefault("activeView", "dashboard");
        views.stream().filter(v -> v.name.equals(open)).findFirst().ifPresent(v -> v.nav.setSelected(true));
        if (uiState.containsKey("analyticsPage")) {
            try {
                analyticsController.selectTab(Integer.parseInt(uiState.get("analyticsPage")));
            } catch (NumberFormatException e) { /* stale value */ }
        }
        expensesController.applySortState(uiState.get("expenseSort"));
    }

    /**
     * Restores the saved window size/position. Applied via setOnShown because the scene's
     * preferred size would otherwise overwrite stage dimensions set before the window is shown.
     * Off-screen positions (e.g. a since-disconnected monitor) are ignored.
     */
    private void applyWindowGeometry(Map<String, String> uiState) {
        Stage stage = state.getStage();
        if (stage == null || uiState.isEmpty()) return;
        try {
            if (uiState.containsKey("winW") && uiState.containsKey("winH")) {
                double w = Double.parseDouble(uiState.get("winW"));
                double h = Double.parseDouble(uiState.get("winH"));
                if (w >= stage.getMinWidth() && h >= stage.getMinHeight()) {
                    stage.setWidth(w);
                    stage.setHeight(h);
                }
            }
            if (uiState.containsKey("winX") && uiState.containsKey("winY")) {
                double x = Double.parseDouble(uiState.get("winX"));
                double y = Double.parseDouble(uiState.get("winY"));
                if (isOnScreen(x, y, stage.getWidth(), stage.getHeight())) {
                    stage.setX(x);
                    stage.setY(y);
                }
            }
            if (Boolean.parseBoolean(uiState.get("winMaximized"))) {
                stage.setMaximized(true);
            }
        } catch (NumberFormatException ignored) { /* stale geometry — keep defaults */ }
    }

    /** True if the given window rectangle overlaps any currently-attached screen. */
    private boolean isOnScreen(double x, double y, double w, double h) {
        for (Screen screen : Screen.getScreens()) {
            if (screen.getVisualBounds().intersects(x, y, Math.max(w, 1), Math.max(h, 1))) {
                return true;
            }
        }
        return false;
    }

    // ======================== PROFILES ========================

    private void updateProfileMenu() {
        ProfileManager profiles = state.getProfileManager();
        String active = profiles.getActiveProfile();
        List<String> names = profiles.listProfiles();
        profileMenu.setText(active);
        profileMenu.getItems().clear();
        ToggleGroup group = new ToggleGroup();
        for (String name : names) {
            RadioMenuItem item = new RadioMenuItem(name);
            item.setToggleGroup(group);
            item.setSelected(name.equals(active));
            item.setOnAction(e -> { if (!name.equals(profiles.getActiveProfile())) switchToProfile(name, true); });
            profileMenu.getItems().add(item);
        }
        MenuItem delete = menuItem("Delete “" + active + "”…", this::deleteProfile);
        delete.setDisable(names.size() <= 1);
        profileMenu.getItems().addAll(new SeparatorMenuItem(), menuItem("New profile…", this::createProfile),
            menuItem("Rename “" + active + "”…", this::renameProfile), delete);
    }

    private static MenuItem menuItem(String text, Runnable action) {
        MenuItem item = new MenuItem(text);
        item.setOnAction(e -> action.run());
        return item;
    }

    /** @param keepCurrentUi save the current profile's screen and sort first (not when it was just deleted) */
    private void switchToProfile(String profileName, boolean keepCurrentUi) {
        if (keepCurrentUi) saveUIState();
        Toast.clear();
        state.clearLastSaveError();
        state.setStorage(new FileStorage(state.getProfileManager().getProfileDir(profileName)));
        state.setManager(new ExpenseManager());
        loadLedger(profileName);
        state.loadProfileData();

        // Persist the switch first: the Import screen loads the active profile's import history.
        try {
            state.getProfileManager().setActiveProfile(profileName);
        } catch (Exception e) {
            System.err.println("Error saving active profile: " + e.getMessage());
        }

        initScreens();
        state.getStage().setTitle("Expense Tracker - " + profileName);
        state.setProjectionsNeedUpdate(true);
        updateProfileMenu();
        state.setSelectedYearMonth(YearMonth.now());
        refreshAll();
        restoreUIState();
        showLatestMonthWithDataIfEmpty();
        showLoadWarningsIfAny();
    }

    private void loadLedger(String profileName) {
        FileStorage storage = state.getStorage();
        ExpenseManager manager = state.getManager();
        List<String> categories = List.of();
        try {
            categories = storage.loadCategories();
        } catch (Exception e) {
            System.err.println("Error loading categories for profile " + profileName + ": " + e.getMessage());
        }
        state.getCategories().setAll(!categories.isEmpty() ? categories
            : List.of("Food", "Transport", "Entertainment", "Utilities", "Other"));
        storage.migrateFromExcelIfNeeded();
        try {
            manager.setOverrides(storage.loadRecurringOverrides());
        } catch (Exception e) {
            System.err.println("Error loading recurring overrides for profile " + profileName + ": " + e.getMessage());
        }
        try {
            manager.loadExpenses(storage.loadExpenses());
            // Upgrade path: persist minted series ids so overrides keyed to them survive.
            if (storage.hadLegacyRecurringOnLoad()) storage.saveExpenses(manager.getExpensesForSave());
        } catch (Exception e) {
            System.err.println("Error loading expenses for profile " + profileName + ": " + e.getMessage());
        }
        state.getIncomes().clear();
        try {
            state.getIncomes().putAll(storage.loadIncomes());
        } catch (Exception e) {
            System.err.println("Error loading incomes for profile " + profileName + ": " + e.getMessage());
        }
    }

    private void showLoadWarningsIfAny() {
        List<String> warnings = state.getStorage().drainParseWarnings();
        if (warnings.isEmpty()) return;
        FileStorage.LoadStats stats = state.getStorage().getLastExpenseLoadStats();
        boolean severe = stats.isSevere();
        Alert alert = new Alert(severe ? Alert.AlertType.ERROR : Alert.AlertType.WARNING);
        alert.initOwner(state.getStage());
        UIUtils.applyStylesheet(alert.getDialogPane());
        alert.setTitle(severe ? "Data Corruption Detected" : "Data Warnings");
        if (severe) {
            alert.setHeaderText(stats.failedLines + " of " + stats.totalLines
                + " expense lines failed to parse — this profile's data may be corrupted.");
            alert.setContentText("Review the details before saving over the file.");
        } else {
            alert.setHeaderText(warnings.size() + " issue(s) found while loading data.");
            alert.setContentText("Some entries were skipped. Expand for details.");
        }
        TextArea details = new TextArea(String.join("\n", warnings));
        details.setEditable(false);
        details.setWrapText(true);
        alert.getDialogPane().setExpandableContent(details);
        alert.showAndWait();
    }

    private void createProfile() {
        askProfileName("New profile", "Create", "", name -> {
            if (!state.getProfileManager().createProfile(name)) return NAME_PROBLEM;
            switchToProfile(name, true);
            return null;
        });
    }

    private void renameProfile() {
        String old = state.getProfileManager().getActiveProfile();
        askProfileName("Rename profile", "Rename", old, name -> {
            if (name.equals(old)) return null;
            saveUIState(); // while storage still points at the existing folder
            if (!state.getProfileManager().renameProfile(old, name)) return NAME_PROBLEM;
            // The old folder no longer exists: rebind storage before anything can save (otherwise
            // saves fail or recreate a ghost profile under the old name), then reload through the
            // normal switch path so the import registry etc. follow.
            state.setStorage(new FileStorage(state.getProfileManager().getProfileDir(name)));
            switchToProfile(name, true);
            return null;
        });
    }

    private static final String NAME_PROBLEM =
        "That name can't be used. It may already exist, contain / or \\, or be open in another program.";

    /** @param use does something with the name; returns what's wrong, or null when it worked */
    private void askProfileName(String title, String action, String initial, Function<String, String> use) {
        TextField name = new TextField(initial);
        new FormDialog(state.getStage(), title, action)
            .note("Each profile keeps its own transactions, budgets and settings.")
            .add(FormDialog.field("Name", name))
            .onSubmit(() -> name.getText().isBlank() ? "Give the profile a name." : use.apply(name.getText().trim()))
            .show(name);
    }

    private void deleteProfile() {
        ProfileManager profiles = state.getProfileManager();
        String doomed = profiles.getActiveProfile();
        if (!UIUtils.confirm(state.getStage(), "Delete “" + doomed + "”?",
            "All its transactions, budgets and settings are permanently deleted. This can't be undone.",
            "Delete profile")) return;
        String next = profiles.listProfiles().stream()
            .filter(p -> !p.equals(doomed)).findFirst().orElse(ProfileManager.DEFAULT_PROFILE);
        if (profiles.deleteProfile(doomed)) {
            // Don't let the switch write UI state back into the deleted folder.
            state.setStorage(new FileStorage(profiles.getProfileDir(next)));
            switchToProfile(next, false);
        } else {
            showError("“" + doomed + "” could not be fully deleted",
                "Some files may be open in another program. The data still loaded here is kept and will be "
                    + "saved again on your next change. Folder: " + profiles.getProfileDir(doomed));
        }
    }
}
