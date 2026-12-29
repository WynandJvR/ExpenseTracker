package com.wyn.expensetracker;

import javafx.application.Platform;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.concurrent.Task;
import javafx.fxml.FXML;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.DragEvent;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.*;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.event.EventHandler;
import javafx.stage.WindowEvent;

import java.io.File;
import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

/**
 * The Import screen. Statements go through {@link StatementImporter} on a background
 * thread and are committed without any review step; the watched folder is scanned on
 * startup and whenever the window regains focus.
 */
public class ImportController {

    private static final DateTimeFormatter PERIOD_FMT = DateTimeFormatter.ofPattern("d MMM yyyy");
    private static final long FOCUS_RESCAN_MILLIS = 60_000;

    @FXML private StackPane dropZone;
    @FXML private VBox dropIdle;
    @FXML private VBox dropBusy;
    @FXML private Label busyLabel;
    @FXML private VBox resultBox;
    @FXML private Label folderLabel;
    @FXML private Label emailLabel;
    @FXML private Button scanNowButton;
    @FXML private Button clearFolderButton;
    @FXML private Button deleteImportButton;
    @FXML private Button removeRuleButton;
    @FXML private TableView<ImportRow> statementsTable;
    @FXML private TableColumn<ImportRow, String> periodColumn;
    @FXML private TableColumn<ImportRow, String> accountColumn;
    @FXML private TableColumn<ImportRow, Number> countColumn;
    @FXML private TableColumn<ImportRow, ImportRow> checkColumn;
    @FXML private TableColumn<ImportRow, String> closingColumn;
    @FXML private TableColumn<ImportRow, String> fileColumn;
    @FXML private TitledPane rulesPane;
    @FXML private TableView<CategorizationRules.RuleEntry> rulesTable;
    @FXML private Label importErrorLabel;

    private SharedState state;
    private ImportRegistry registry;
    private boolean busy;
    /** Older transactions that got a category in the latest import. */
    private int olderSorted;
    /** Repayments recognised in the latest import. */
    private double loanPayments;
    /** Set when import history can't be saved or read; the silent folder scan stops until restart. */
    private boolean autoScanPaused;
    /** path|size|modified of folder files already looked at, so focus scans don't re-read them. */
    private final Set<String> scannedFolderFiles = new HashSet<>();
    private long lastFolderScan;
    /** The latest import, which the receipts found for it are undone together with. */
    private Command lastImport;
    private Set<String> lastImportIds = new HashSet<>();
    /** Receipts were found, but not attached yet. */
    private boolean attaching;
    /** Imports whose payments still have to be looked up in exports read before. */
    private final Set<String> newImports = new HashSet<>();
    /** Exports that couldn't be opened, and how often: a file can be locked for a moment, but not worth trying forever. */
    private final Map<String, Integer> emailFailures = new HashMap<>();
    private boolean focusListenerInstalled;
    private Runnable onReviewUncategorized = () -> {};
    private java.util.function.Consumer<java.time.YearMonth> onImported = ym -> {};
    private final ObservableList<ImportRow> rows = FXCollections.observableArrayList();

    /** One row of the imported-statements table: an import log plus its statement summary, if any. */
    public static class ImportRow {
        final ImportLog log;
        final ImportRegistry.StatementRecord record;

        ImportRow(ImportLog log, ImportRegistry.StatementRecord record) {
            this.log = log;
            this.record = record;
        }
    }

    @FXML
    public void initialize() {
        periodColumn.setCellValueFactory(c -> new ReadOnlyStringWrapper(periodText(c.getValue())));
        accountColumn.setCellValueFactory(c -> {
            ImportRow r = c.getValue();
            String text = r.record != null
                ? r.record.bank + (r.record.account != null ? " · " + r.record.account : "")
                : r.log.getSourceType();
            return new ReadOnlyStringWrapper(text);
        });
        countColumn.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(c.getValue().log.getItemCount()));
        closingColumn.setCellValueFactory(c -> {
            ImportRegistry.StatementRecord r = c.getValue().record;
            return new ReadOnlyStringWrapper(r != null && r.closingBalance != null ? fmt(r.closingBalance) : "—");
        });
        fileColumn.setCellValueFactory(c -> new ReadOnlyStringWrapper(c.getValue().log.getSourceFile()));
        checkColumn.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(c.getValue()));
        checkColumn.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(ImportRow row, boolean empty) {
                super.updateItem(row, empty);
                setText(null);
                if (empty || row == null) {
                    setGraphic(null);
                    return;
                }
                Label badge = new Label();
                badge.getStyleClass().add("badge");
                if (row.record == null || row.record.openingBalance == null) {
                    badge.setText("Not available");
                    badge.getStyleClass().add("badge-neutral");
                    HoverTip.install(badge, "This file doesn't include opening and closing balances.");
                } else if (row.record.reconciled) {
                    badge.setText("✓ Matches");
                    badge.getStyleClass().add("badge-good");
                    HoverTip.install(badge, "Opening balance + money in − money out equals the closing balance, "
                        + "so no transactions were missed.");
                } else {
                    badge.setText("⚠ Check");
                    badge.getStyleClass().add("badge-warn");
                    HoverTip.install(badge, "The imported transactions don't add up to the statement's closing "
                        + "balance. Some lines may not have been read correctly.");
                }
                setGraphic(badge);
            }
        });
        statementsTable.setItems(rows);
        Label empty = new Label("Nothing imported yet. Drop a statement above.");
        empty.getStyleClass().add("empty-state-hint");
        statementsTable.setPlaceholder(empty);
        removeRuleButton.disableProperty().bind(rulesTable.getSelectionModel().selectedItemProperty().isNull());
        deleteImportButton.disableProperty().bind(statementsTable.getSelectionModel().selectedItemProperty().isNull());

        Ui.hideWhenEmpty(importErrorLabel);
        setupDropZone();
    }

    public void init(SharedState state) {
        this.state = state;
        rulesTable.setItems(state.getCategorizationRules().getRuleEntries());
        Label rulesEmpty = new Label("No rules yet. Change a transaction's category and a rule is added for you.");
        rulesEmpty.getStyleClass().add("empty-state-hint");
        rulesEmpty.setWrapText(true);
        rulesTable.setPlaceholder(rulesEmpty);

        ProfileManager pm = state.getProfileManager();
        registry = new ImportRegistry(pm.getProfileDir(pm.getActiveProfile()));
        registry.load();
        state.setImportRegistry(registry);
        scannedFolderFiles.clear();
        newImports.clear();
        emailFailures.clear();
        lastImport = null;
        lastImportIds = new HashSet<>();
        attaching = false;
        autoScanPaused = registry.isLoadFailed() || state.getStorage().isExpenseSaveBlocked();
        if (registry.isLoadFailed()) {
            showMsg("Your import history couldn't be read (the file may be locked by OneDrive or antivirus). "
                + "Importing is paused until you restart the app, so nothing gets imported twice.", true);
        } else if (state.getStorage().isExpenseSaveBlocked()) {
            // The ledger in memory isn't your real data; leave import history alone.
            showMsg("Your transactions couldn't be loaded, so automatic importing is paused.", true);
        } else {
            reconcileHistoryWithLedger(state.getStorage().wasLastExpenseLoadLossy());
        }

        refreshRows();
        updateFolderUi();
        updateEmailUi();
        resultBox.getChildren().clear();
        resultBox.setVisible(false);
        resultBox.setManaged(false);

        if (!focusListenerInstalled && state.getStage() != null) {
            focusListenerInstalled = true;
            state.getStage().focusedProperty().addListener((obs, was, focused) -> {
                if (!focused) return;
                if (System.currentTimeMillis() - lastFolderScan > FOCUS_RESCAN_MILLIS) scanFolder(false);
                scanEmail(Set.of()); // the user may be back from downloading it
            });
        }
        // Pick up statements saved into the folder since the app last ran.
        Platform.runLater(() -> {
            scanFolder(false);
            scanEmail(Set.of());
        });
    }

    /**
     * Imports whose transactions are no longer in the ledger:
     *  - after a lossy load (an unreadable file was set aside), forget them without
     *    dismissing, so re-importing the statements rebuilds the data;
     *  - otherwise the user deleted those rows themselves, so treat it like "Remove import":
     *    dismiss the file (the folder scan won't bring it back) and drop its history row.
     */
    private void reconcileHistoryWithLedger(boolean ledgerWasLossy) {
        Set<String> present = new HashSet<>();
        for (Expense e : state.getManager().getExpenses()) {
            if (e.getImportId() != null) present.add(e.getImportId());
        }
        boolean changed = false;
        for (ImportRegistry.StatementRecord r : registry.getStatements()) {
            if (present.contains(r.importId)) continue;
            if (ledgerWasLossy) registry.purge(r.importId); else registry.forget(r.importId);
            changed = true;
        }
        // Either way the history rows for those imports are stale.
        changed |= state.getImportLogs().removeIf(log -> !present.contains(log.getImportId()));
        if (changed) saveRegistryQuietly();
    }

    /** Told the newest month in each successful import, so the main window can show it. */
    public void setOnImported(java.util.function.Consumer<java.time.YearMonth> r) {
        this.onImported = r != null ? r : ym -> {};
    }

    /** Called by the main window so the "Review" link can open the uncategorised transactions. */
    public void setOnReviewUncategorized(Runnable r) {
        this.onReviewUncategorized = r != null ? r : () -> {};
    }

    public void refresh() {
        rulesTable.refresh();
        rulesPane.setText("Categorisation rules (" + state.getCategorizationRules().getRules().size() + ")");
        refreshRows();
    }

    // ------------------------------------------------------------ statement import

    @FXML
    private void handleImportStatement() {
        FileChooser fileChooser = new FileChooser();
        fileChooser.setTitle("Import Bank Statements");
        fileChooser.getExtensionFilters().addAll(
            new FileChooser.ExtensionFilter("Bank statements and exported email", "*.pdf", "*.csv", "*.ofx", "*.qfx", "*.qif", "*.zip", "*.mbox", "*.eml"),
            new FileChooser.ExtensionFilter("All files", "*.*")
        );
        if (registry.getAutoImportFolder() != null) {
            File dir = new File(registry.getAutoImportFolder());
            if (dir.isDirectory()) fileChooser.setInitialDirectory(dir);
        }
        List<File> files = fileChooser.showOpenMultipleDialog(state.getStage());
        if (files != null && !files.isEmpty()) importFiles(files, true);
    }

    private void setupDropZone() {
        dropZone.setOnDragOver((DragEvent e) -> {
            if (e.getDragboard().hasFiles() && !busy) {
                e.acceptTransferModes(TransferMode.COPY);
                if (!dropZone.getStyleClass().contains("drop-zone-active")) {
                    dropZone.getStyleClass().add("drop-zone-active");
                }
            }
            e.consume();
        });
        dropZone.setOnDragExited(e -> dropZone.getStyleClass().remove("drop-zone-active"));
        dropZone.setOnDragDropped(e -> {
            boolean ok = false;
            if (e.getDragboard().hasFiles() && !busy) {
                List<File> files = new ArrayList<>();
                for (File f : e.getDragboard().getFiles()) {
                    if (f.isDirectory()) {
                        File[] inner = f.listFiles();
                        if (inner != null) files.addAll(Arrays.asList(inner));
                    } else {
                        files.add(f);
                    }
                }
                importFiles(files, true);
                ok = true;
            }
            e.setDropCompleted(ok);
            e.consume();
        });
    }

    /**
     * Runs the pipeline for {@code files} in the background and commits the result.
     * @param interactive true when the user started it (always report); false for the
     *                    silent folder scan (report only if something was imported)
     */
    private void importFiles(List<File> files, boolean interactive) {
        importFiles(files, interactive, !interactive);
    }

    /**
     * @param respectDismissed skip files whose import the user removed earlier (folder scans);
     *                         false when the user picked or dropped the files themselves
     */
    private void importFiles(List<File> files, boolean interactive, boolean respectDismissed) {
        if (busy) return;
        if (registry.isLoadFailed() || state.getStorage().isExpenseSaveBlocked()) {
            // Without the history we can't tell what's already imported; don't risk duplicates.
            if (interactive) showMsg("Importing is paused because your saved data couldn't be read. Restart the app to try again.", true);
            return;
        }
        List<File> supported = files.stream().filter(StatementImporter::isSupported)
            .sorted(Comparator.comparing(File::getName)).collect(Collectors.toList());
        List<File> mail = interactive ? files.stream().filter(MailReader::isMail).toList() : List.of();
        if (supported.isEmpty()) {
            if (!mail.isEmpty()) findReceipts(mail, null, true);
            else if (interactive) showMsg("Those files aren't bank statements (PDF, CSV, OFX or QIF) or exported email (ZIP or MBOX).", true);
            return;
        }
        // Snapshot everything the background thread reads (rules, history, ledger) here on the FX thread.
        StatementImporter importer = new StatementImporter(state.getCategorizationRules(), registry,
            new ArrayList<>(state.getManager().getExpenses()));
        ExpenseManager managerAtStart = state.getManager();
        ImportRegistry registryAtStart = registry;

        Task<List<StatementImporter.Prepared>> task = new Task<>() {
            @Override
            protected List<StatementImporter.Prepared> call() {
                List<StatementImporter.Prepared> out = new ArrayList<>();
                for (int i = 0; i < supported.size(); i++) {
                    File f = supported.get(i);
                    updateMessage("Reading " + f.getName() + " (" + (i + 1) + " of " + supported.size() + ")…");
                    out.add(importer.prepare(f, null, respectDismissed));
                }
                return out;
            }
        };
        setBusy(true);
        busyLabel.textProperty().bind(task.messageProperty());
        task.setOnSucceeded(e -> {
            busyLabel.textProperty().unbind();
            List<StatementImporter.Prepared> prepared = new ArrayList<>(task.getValue());
            if (state.getManager() != managerAtStart || registry != registryAtStart) {
                // The profile changed while files were being read: don't import into the wrong one.
                setBusy(false);
                return;
            }
            if (!interactive) {
                for (StatementImporter.Prepared p : prepared) scannedFolderFiles.add(folderKey(p.file));
            }
            // CSVs whose columns couldn't be recognised get one chance at manual mapping.
            if (interactive) {
                for (int i = 0; i < prepared.size(); i++) {
                    StatementImporter.Prepared p = prepared.get(i);
                    if (StatementImporter.NEEDS_CSV_MAPPING.equals(p.problem)) {
                        StatementParseResult mapped = mapCsvManually(p.file);
                        if (mapped != null) prepared.set(i, importer.prepare(p.file, mapped));
                    }
                }
            }
            Set<String> before = importIds();
            try {
                commit(prepared, interactive);
            } finally {
                setBusy(false);
            }
            // Receipts are matched to payments, so email dropped along with statements waits for them.
            Set<String> added = importIds();
            added.removeAll(before);
            if (!mail.isEmpty() && importErrorLabel.getText().isEmpty()) {
                newImports.addAll(added); // earlier exports are looked at afterwards
                findReceipts(mail, null, true);
            } else {
                scanEmail(added);
            }
        });
        task.setOnFailed(e -> {
            busyLabel.textProperty().unbind();
            setBusy(false);
            showMsg("Import failed: " + task.getException().getMessage(), true);
        });
        Thread t = new Thread(task, "statement-import");
        t.setDaemon(true);
        t.start();
    }

    // ------------------------------------------------------------ receipts from email

    /** Opens Google's export page in the user's browser. The download is picked up by {@link #scanEmail}. */
    @FXML
    private void handleGetEmail() {
        registry.askedForEmail(System.currentTimeMillis());
        saveRegistryQuietly();
        updateEmailUi();
        EmailExport.openPage(e -> Platform.runLater(() -> {
            UIUtils.copyToClipboard(EmailExport.PAGE);
            showMsg("Couldn't open your browser. The link is copied, so you can paste it there: " + EmailExport.PAGE, true);
        }));
    }

    private void updateEmailUi() {
        emailLabel.setText(registry.getEmailAskedFor() == 0
            ? "Opens Google's export page with only your mail picked. Click Next step, then Create export. The app never signs in to your email."
            : "On Google's page: Next step, then Create export (monthly for a year saves doing this again). Google emails you when it's ready. "
                + "Download it, come back here, and the receipts are added by themselves.");
    }

    private Set<String> importIds() {
        return state.getManager().getExpenses().stream().map(Expense::getImportId).filter(Objects::nonNull)
            .collect(Collectors.toCollection(HashSet::new));
    }

    /**
     * Reads exported email that has arrived since the last look. Exports read before are only opened
     * again for the payments of new imports, whose receipts may be in there too.
     */
    private void scanEmail(Set<String> added) {
        newImports.addAll(added);
        if (registry == null || busy || attaching || autoScanPaused) return;
        String folder = registry.getAutoImportFolder();
        List<File> found = EmailExport.find(EmailExport.downloads(), registry.getEmailAskedFor(), folder == null ? null : new File(folder));
        List<File> unread = found.stream().filter(f -> !registry.isEmailRead(EmailExport.key(f)))
            .filter(f -> emailFailures.getOrDefault(EmailExport.key(f), 0) < 3).toList();
        if (!unread.isEmpty()) {
            findReceipts(unread, null, false);
            return;
        }
        if (newImports.isEmpty()) return;
        Set<String> imports = new HashSet<>(newImports); // typed-in payments have no import, which Set.copyOf can't look up
        newImports.clear();
        // An export can't hold receipts for payments made after it.
        LocalDate first = state.getManager().getExpenses().stream().filter(e -> imports.contains(e.getImportId()))
            .map(Expense::getDate).min(Comparator.naturalOrder()).orElse(LocalDate.now());
        List<File> useful = found.stream().filter(f -> !LocalDate.ofInstant(java.time.Instant.ofEpochMilli(f.lastModified()),
            java.time.ZoneId.systemDefault()).isBefore(first)).toList();
        if (!useful.isEmpty()) findReceipts(useful, imports, false);
    }

    /**
     * Looks through exported email for receipts of payments that don't have one yet.
     *
     * @param imports     only for payments of these imports; null for all
     * @param interactive whether the user chose the files, and so wants to hear when nothing came of it
     */
    private void findReceipts(List<File> mail, Set<String> imports, boolean interactive) {
        ExpenseManager managerAtStart = state.getManager();
        ImportRegistry registryAtStart = registry;
        List<Expense> waiting = ReceiptMatcher.waiting(managerAtStart.getExpenses()).stream()
            .filter(e -> imports == null || imports.contains(e.getImportId())).toList();
        if (waiting.isEmpty()) {
            // Not marked as read: there may be payments to match once a statement is in.
            if (interactive) showMsg("There are no payments that need a receipt. Import your bank statements first.", true);
            return;
        }
        Map<File, String> keys = new HashMap<>();
        for (File f : mail) keys.put(f, EmailExport.key(f));
        // What the user turned down before is only offered again when they bring the file themselves.
        Set<String> used = registry.usedEmails(managerAtStart.getExpenses(), !interactive);
        java.time.LocalDate since = waiting.stream().map(Expense::getDate).min(Comparator.naturalOrder()).orElseThrow().minusDays(7);
        ReceiptMatcher matcher = new ReceiptMatcher(state.getCurrencyManager());
        int[] emails = {0};
        List<String> unreadable = new ArrayList<>(), read = new ArrayList<>();
        Task<List<ReceiptMatcher.Match>> task = new Task<>() {
            @Override
            protected List<ReceiptMatcher.Match> call() {
                List<ReceiptMatcher.Candidate> receipts = new ArrayList<>(), taken = new ArrayList<>();
                for (File f : mail) {
                    updateMessage("Looking for receipts in " + f.getName() + "…");
                    try {
                        emails[0] += MailReader.read(f, new MailReader.Wanted(since, ReceiptMatcher::isReceipt), email -> {
                            ReceiptMatcher.Candidate c = matcher.candidate(email, ImportController::pdfWords);
                            if (c != null && matcher.isUseful(c, waiting)) (used.contains(c.id()) ? taken : receipts).add(c);
                        });
                        read.add(keys.get(f));
                    } catch (IOException e) {
                        unreadable.add("Couldn't read all of " + shortName(f) + ": " + e.getMessage());
                    }
                }
                return matcher.match(waiting, receipts, taken);
            }
        };
        if (interactive) showMsg("", false);
        setBusy(true);
        busyLabel.textProperty().bind(task.messageProperty());
        task.setOnFailed(e -> {
            busyLabel.textProperty().unbind();
            setBusy(false);
            keys.values().forEach(key -> emailFailures.merge(key, 1, Integer::sum));
            showMsg("Couldn't read that email file: " + task.getException().getMessage(), true);
        });
        task.setOnSucceeded(e -> {
            busyLabel.textProperty().unbind();
            setBusy(false);
            if (state.getManager() != managerAtStart || registry != registryAtStart) { // another profile was opened meanwhile
                scanEmail(Set.of());
                return;
            }
            read.forEach(registryAtStart::emailRead);
            for (String key : keys.values()) if (!read.contains(key)) emailFailures.merge(key, 1, Integer::sum);
            saveRegistryQuietly();
            List<ReceiptMatcher.Match> found = task.getValue();
            if (!unreadable.isEmpty()) showMsg(String.join("\n", unreadable), true);
            else if (found.isEmpty() && !interactive) {
                if (imports == null) Toast.show("Read your exported email, but found no new receipts");
            } else if (emails[0] == 0) showMsg("There's no email in that file. Use the zip from Google Takeout, or an .mbox file.", true);
            else if (found.isEmpty()) showMsg("Read " + String.format(Locale.ENGLISH, "%,d", emails[0]) + " emails, but found no receipts for payments that don't have one yet.", false);
            // Only what could be wrong is worth a question.
            List<ReceiptMatcher.Match> sure = found.stream().filter(ReceiptMatcher.Match::sure).toList();
            List<ReceiptMatcher.Match> unsure = found.stream().filter(m -> !m.sure()).toList();
            boolean allRead = read.size() == keys.size(); // a locked file is tried again when the user comes back
            attaching = true;
            whenNoDialogIsOpen(() -> {
                if (state.getManager() != managerAtStart || registry != registryAtStart) return;
                attaching = false;
                String problem = sure.isEmpty() ? null : attachReceipts(sure);
                if (problem != null) {
                    showMsg(problem, true);
                    for (String key : read) {
                        registry.emailUnread(key);
                        emailFailures.merge(key, 1, Integer::sum);
                    }
                    saveRegistryQuietly();
                }
                if (!unsure.isEmpty()) ask(unsure);
                if (allRead && problem == null && !newImports.isEmpty()) scanEmail(Set.of()); // statements that came in meanwhile
            });
        });
        Thread thread = new Thread(task, "find-receipts");
        thread.setDaemon(true);
        thread.start();
    }

    /** Attaching replaces transactions, which would pull them out from under a form that's open on one. */
    private void whenNoDialogIsOpen(Runnable action) {
        boolean open = javafx.stage.Window.getWindows().stream()
            .anyMatch(w -> w instanceof javafx.stage.Stage s && s != state.getStage() && s.isShowing() && s.getOwner() != null);
        javafx.animation.PauseTransition wait = new javafx.animation.PauseTransition(javafx.util.Duration.millis(open ? 500 : 1));
        wait.setOnFinished(e -> Platform.runLater(() -> { // a dialog can't be shown from within an animation
            if (open) whenNoDialogIsOpen(action); else action.run();
        }));
        wait.play();
    }

    private void ask(List<ReceiptMatcher.Match> unsure) {
        ImportRegistry asked = registry;
        ReceiptsDialog.form(state, unsure, this::attachReceipts).show(null);
        if (registry != asked) return;
        Set<String> attached = registry.usedEmails(state.getManager().getExpenses(), false);
        for (ReceiptMatcher.Match m : unsure) if (!attached.contains(m.id())) registry.receiptDeclined(m.id());
        saveRegistryQuietly();
    }

    /** Receipts of the latest import are undone together with it; those of earlier payments are a step of their own. */
    private String attachReceipts(List<ReceiptMatcher.Match> chosen) {
        List<ReceiptMatcher.Match> ofImport = chosen.stream().filter(m -> lastImportIds.contains(m.payment().getImportId())).toList();
        List<ReceiptMatcher.Match> earlier = chosen.stream().filter(m -> !lastImportIds.contains(m.payment().getImportId())).toList();
        int waiting = ReceiptMatcher.waiting(state.getManager().getExpenses()).size();
        boolean changed = false, joined = false;
        for (List<ReceiptMatcher.Match> part : List.of(ofImport, earlier)) {
            if (part.isEmpty()) continue;
            TransactionActions.Result r = new TransactionActions(state).attachReceipts(part);
            if (!r.ok()) return r.error();
            changed |= r.changed();
            if (part == ofImport && r.changed()) joined = joinImport(part);
        }
        if (!changed) return "These payments have changed since the email was read. Import it again.";
        // Payments changed while the email was being read are left alone.
        int attached = waiting - ReceiptMatcher.waiting(state.getManager().getExpenses()).size();
        String done = "Attached " + attached + " receipt" + (attached == 1 ? "" : "s");
        if (joined) Toast.show(done); // Undo would take the import back too, or only some of the receipts
        else state.confirmWithUndo(done);
        return null;
    }

    /** Undoing an import takes its receipts with it, without turning them down: importing it again finds them again. */
    private boolean joinImport(List<ReceiptMatcher.Match> attached) {
        ImportRegistry reg = registry;
        Command joined = state.getManager().joinLast(lastImport, new Command() {
            @Override public void execute() {}
            @Override public void undo() { // steps are undone last to first, so this comes after everything else
                attached.forEach(m -> reg.receiptForgotten(m.id()));
                saveRegistryQuietly();
            }
        });
        if (joined != null) lastImport = joined;
        return joined != null;
    }

    /** The first pages of a PDF as text; "" if it can't be read. */
    private static String pdfWords(byte[] pdf) {
        try (org.apache.pdfbox.pdmodel.PDDocument doc = org.apache.pdfbox.pdmodel.PDDocument.load(pdf)) {
            org.apache.pdfbox.text.PDFTextStripper stripper = new org.apache.pdfbox.text.PDFTextStripper();
            stripper.setEndPage(4);
            return stripper.getText(doc);
        } catch (IOException | RuntimeException | StackOverflowError e) { // a damaged file mustn't stop the rest
            return "";
        }
    }

    private void commit(List<StatementImporter.Prepared> prepared, boolean interactive) {
        List<StatementImporter.Prepared> work = prepared.stream()
            .filter(StatementImporter.Prepared::hasWork).collect(Collectors.toList());

        if (!work.isEmpty()) {
            List<Expense> all = new ArrayList<>();
            List<ImportLog> logs = new ArrayList<>();
            List<ImportRegistry.StatementRecord> records = new ArrayList<>();
            Map<String, List<String>> fingerprints = new HashMap<>();
            for (StatementImporter.Prepared p : work) {
                String importId = "IMP-" + UUID.randomUUID();
                List<Expense> expenses = StatementImporter.toExpenses(p, importId,
                    state.getCurrencyManager().getBaseCurrency());
                all.addAll(expenses);
                logs.add(new ImportLog(importId, LocalDateTime.now(), p.file.getName(), p.sourceType(), expenses.size()));
                records.add(StatementImporter.recordFor(p, importId));
                fingerprints.put(importId, StatementImporter.fingerprintsOf(p));
            }
            ExpenseManager manager = state.getManager();
            ImportRegistry reg = registry;
            boolean[] rollingBack = {false};
            // Rules and the shop list may know more by now than when older statements came in.
            Map<Expense, String> older = categoriesForUncategorized(state);
            older.values().retainAll(new HashSet<>(state.getCategories())); // one the user deleted stays gone
            for (Expense e : all) {
                String bought = refundedCategory(state, e, java.util.stream.Stream.concat(all.stream(), manager.getExpenses().stream()));
                if (bought != null) e.setCategory(bought);
            }
            loanPayments = new Loans(state).recognise(all);
            Map<Expense, String> olderWere = new java.util.IdentityHashMap<>();
            older.keySet().forEach(e -> olderWere.put(e, e.getCategory()));
            olderSorted = older.size();
            java.util.stream.Stream.concat(all.stream().map(Expense::getCategory), older.values().stream()).distinct()
                .filter(c -> !state.getCategories().contains(c)).toList().forEach(state.getCategories()::add);
            Command cmd = new Command() {
                @Override public void execute() {
                    manager.addExpenses(all);
                    older.forEach(TransactionType::recategorize);
                    for (ImportRegistry.StatementRecord r : records) reg.record(r, fingerprints.get(r.importId));
                    state.getImportLogs().addAll(logs);
                    saveRegistryQuietly(); // also on redo, so a restart doesn't re-import it
                }
                @Override public void undo() {
                    olderWere.forEach(TransactionType::recategorize);
                    for (Expense e : all) manager.removeExpense(e);
                    // Undo marks the files dismissed so the folder scan doesn't re-import them; a
                    // rollback after a failed save doesn't (the file should be retried later).
                    for (ImportRegistry.StatementRecord r : records) {
                        if (rollingBack[0]) reg.purge(r.importId); else reg.forget(r.importId);
                    }
                    state.getImportLogs().removeAll(logs);
                    saveRegistryQuietly();
                }
            };
            try {
                manager.executeCommand(cmd);
                lastImport = cmd;
                lastImportIds = new HashSet<>(fingerprints.keySet());
            } catch (Exception ex) {
                showMsg("Couldn't import: " + ex.getMessage(), true);
                return;
            }
            try {
                state.saveExpenses();
            } catch (Exception ex) {
                rollingBack[0] = true;
                manager.rollbackLastCommand();
                autoScanPaused = true;
                showMsg("Couldn't save the import (" + ex.getMessage() + "). Nothing was imported; "
                    + "automatic importing is paused until you restart the app.", true);
                return;
            }
            try {
                registry.save();
                state.getStorage().saveImportLogs(new ArrayList<>(state.getImportLogs()));
                state.getStorage().saveCategories(state.getCategories());
            } catch (IOException ex) {
                autoScanPaused = true;
                showMsg("Transactions saved, but import history couldn't be saved (" + ex.getMessage()
                    + "). Automatic importing is paused so nothing is imported twice.", true);
            }
            state.requestRefresh();
            all.stream().map(Expense::getDate).max(Comparator.naturalOrder())
                .ifPresent(d -> onImported.accept(java.time.YearMonth.from(d)));
        }
        refreshRows();
        if (interactive || !work.isEmpty()) showResult(prepared);
    }

    private void showResult(List<StatementImporter.Prepared> prepared) {
        resultBox.getChildren().clear();
        int imported = 0;
        long uncategorized = 0;
        double in = 0, out = 0;
        for (StatementImporter.Prepared p : prepared) {
            if (!p.hasWork()) continue;
            imported += p.newItems.size();
            uncategorized += p.uncategorizedCount();
            for (ImportItem i : p.newItems) {
                if (i.isTransfer()) continue;
                if (i.isCredit() && !i.isRefund()) in += i.getAmount();
                else if (!i.isCredit()) out += i.getAmount();
            }
        }

        Label title = new Label(imported > 0
            ? "Imported " + imported + " transaction" + (imported == 1 ? "" : "s")
            : "Nothing new to import");
        title.getStyleClass().add("card-title");
        resultBox.getChildren().add(title);
        if (imported > 0) {
            Label totals = new Label("Money in " + fmt(in) + "  ·  Money out " + fmt(out)
                + "  (transfers between your own accounts are left out)");
            totals.getStyleClass().add("muted-text");
            resultBox.getChildren().add(totals);
        }

        if (imported > 0 && loanPayments > 0) {
            Label paid = new Label(fmt(loanPayments) + " of it paid back loans, so it came off what you owe.");
            paid.getStyleClass().add("muted-text");
            resultBox.getChildren().add(paid);
        }

        List<StatementImporter.Prepared> seen = prepared.stream().filter(p -> p.problem == null && p.skippedWholeFile && !p.dismissed).toList();
        for (StatementImporter.Prepared p : prepared) {
            if (seen.size() < 2 || !seen.contains(p)) resultBox.getChildren().add(resultLine(p));
        }
        if (seen.size() > 1) resultBox.getChildren().add(resultLine("–", "result-neutral", seen.size() + " other statements were already imported"));
        if (imported > 0 && olderSorted > 0) {
            Label sorted = new Label("Also found a category for " + olderSorted + " older transaction" + (olderSorted == 1 ? "" : "s") + " that didn't have one.");
            sorted.getStyleClass().add("muted-text");
            sorted.setWrapText(true);
            resultBox.getChildren().add(sorted);
        }

        if (uncategorized > 0) {
            Button review = new Button("Review " + uncategorized + " uncategorised");
            review.getStyleClass().add("accent-button");
            review.setOnAction(e -> onReviewUncategorized.run());
            Label hint = new Label("Pick a category once and similar transactions are sorted automatically from then on.");
            hint.getStyleClass().add("muted-text");
            hint.setWrapText(true);
            HBox row = new HBox(12, review, hint);
            row.setAlignment(Pos.CENTER_LEFT);
            row.setPadding(new Insets(6, 0, 0, 0));
            resultBox.getChildren().add(row);
        }
        resultBox.setVisible(true);
        resultBox.setManaged(true);
        if (imported > 0) state.confirmWithUndo("Imported " + imported + " transaction" + (imported == 1 ? "" : "s"));
    }

    private HBox resultLine(StatementImporter.Prepared p) {
        Label icon = new Label();
        Label text = new Label();
        text.setWrapText(true);
        icon.getStyleClass().add("result-icon");
        if (p.problem != null) {
            icon.setText("✕");
            icon.getStyleClass().add("result-bad");
            text.setText(shortName(p.file) + " — " + p.problem);
        } else if (p.skippedWholeFile) {
            icon.setText("–");
            icon.getStyleClass().add("result-neutral");
            text.setText(shortName(p.file) + (p.dismissed
                ? " — you removed this import earlier (drop the file here to bring it back)"
                : " — already imported"));
        } else {
            StatementParseResult s = p.statement;
            StringBuilder sb = new StringBuilder(shortName(p.file)).append(" — ")
                .append(p.newItems.size()).append(" transactions");
            if (s.getPeriodStart() != null && s.getPeriodEnd() != null) {
                sb.append(", ").append(s.getPeriodStart().format(PERIOD_FMT)).append(" to ")
                  .append(s.getPeriodEnd().format(PERIOD_FMT));
            }
            if (p.alreadyImported > 0) sb.append(" (").append(p.alreadyImported).append(" already imported)");
            if (p.duplicatesOfManualEntries > 0) {
                sb.append(" (").append(p.duplicatesOfManualEntries).append(" matched entries you'd added by hand)");
            }
            if (s.canReconcile()) {
                if (s.isReconciled()) {
                    sb.append(" · balances match");
                    icon.setText("✓");
                    icon.getStyleClass().add("result-good");
                } else {
                    sb.append(" · balances are off by ").append(fmt(Math.abs(s.reconciliationDifference())));
                    icon.setText("!");
                    icon.getStyleClass().add("result-warn");
                }
            } else {
                icon.setText("✓");
                icon.getStyleClass().add("result-good");
            }
            text.setText(sb.toString());
        }
        HBox row = new HBox(10, icon, text);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private static HBox resultLine(String mark, String style, String what) {
        Label icon = Ui.label(mark, "result-icon");
        icon.getStyleClass().add(style);
        HBox row = new HBox(10, icon, Ui.wrapped(what, "label"));
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    /** Banks give their files endless names; the start says which one it is. */
    private static String shortName(File f) {
        String name = f.getName();
        return name.length() <= 48 ? name : name.substring(0, 30).trim() + "…" + name.substring(name.lastIndexOf('.') < 0 ? name.length() : Math.max(30, name.lastIndexOf('.')));
    }

    private void setBusy(boolean b) {
        busy = b;
        dropIdle.setVisible(!b);
        dropIdle.setManaged(!b);
        dropBusy.setVisible(b);
        dropBusy.setManaged(b);
        scanNowButton.setDisable(b);
    }

    // ------------------------------------------------------------ watched folder

    @FXML
    private void handleChooseFolder() {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle("Folder where you save bank statements");
        if (registry.getAutoImportFolder() != null) {
            File current = new File(registry.getAutoImportFolder());
            if (current.isDirectory()) chooser.setInitialDirectory(current);
        }
        File dir = chooser.showDialog(state.getStage());
        if (dir == null) return;
        registry.setAutoImportFolder(dir.getAbsolutePath());
        saveRegistryQuietly();
        updateFolderUi();
        scanFolder(true);
    }

    @FXML
    private void handleClearFolder() {
        registry.setAutoImportFolder(null);
        saveRegistryQuietly();
        updateFolderUi();
    }

    @FXML
    private void handleScanNow() {
        scanFolder(true);
    }

    private void scanFolder(boolean interactive) {
        if (registry == null || busy) return;
        if (autoScanPaused && !interactive) return;
        String folder = registry.getAutoImportFolder();
        if (folder == null) return;
        lastFolderScan = System.currentTimeMillis();
        File dir = new File(folder);
        File[] files = dir.listFiles();
        if (files == null) {
            if (interactive) showMsg("Can't open the statements folder: " + folder, true);
            return;
        }
        List<File> candidates = new ArrayList<>();
        for (File f : files) {
            // Plain .txt files in a documents folder are usually notes, not statements.
            if (f.getName().toLowerCase().endsWith(".txt")) continue;
            // The silent scan skips files it has already looked at (unchanged since).
            if (!interactive && scannedFolderFiles.contains(folderKey(f))) continue;
            candidates.add(f);
        }
        if (candidates.isEmpty()) {
            if (interactive) showResult(List.of());
            return;
        }
        // "Check now" is explicit, but it still shouldn't resurrect imports the user removed.
        importFiles(candidates, interactive, true);
    }

    private static String folderKey(File f) {
        return f.getAbsolutePath() + "|" + f.length() + "|" + f.lastModified();
    }

    private void updateFolderUi() {
        String folder = registry.getAutoImportFolder();
        boolean set = folder != null;
        folderLabel.setText(set
            ? folder + "\nNew statements saved here are imported automatically when the app opens."
            : "Choose where you save your statements and new ones are imported whenever the app opens.");
        scanNowButton.setVisible(set);
        scanNowButton.setManaged(set);
        clearFolderButton.setVisible(set);
        clearFolderButton.setManaged(set);
    }

    // ------------------------------------------------------------ imported statements

    private void refreshRows() {
        if (registry == null) return;
        Map<String, ImportRegistry.StatementRecord> byId = new HashMap<>();
        for (ImportRegistry.StatementRecord r : registry.getStatements()) byId.put(r.importId, r);
        List<ImportRow> list = new ArrayList<>();
        for (ImportLog log : state.getImportLogs()) list.add(new ImportRow(log, byId.get(log.getImportId())));
        list.sort(Comparator.comparing((ImportRow r) -> r.record != null && r.record.periodEnd != null
            ? r.record.periodEnd.atStartOfDay() : r.log.getTimestamp()).reversed());
        rows.setAll(list);
    }

    private String periodText(ImportRow r) {
        if (r.record != null && r.record.periodStart != null && r.record.periodEnd != null) {
            return r.record.periodStart.format(PERIOD_FMT) + " – " + r.record.periodEnd.format(PERIOD_FMT);
        }
        List<LocalDate> dates = state.getManager().getExpenses().stream()
            .filter(e -> r.log.getImportId().equals(e.getImportId()))
            .map(Expense::getDate).sorted().collect(Collectors.toList());
        if (dates.isEmpty()) return "Imported " + r.log.getTimestampDisplay();
        return dates.get(0).format(PERIOD_FMT) + " – " + dates.get(dates.size() - 1).format(PERIOD_FMT);
    }

    @FXML
    private void handleDeleteImport() {
        ImportRow selected = statementsTable.getSelectionModel().getSelectedItem();
        if (selected == null) return;
        ImportLog log = selected.log;
        ExpenseManager manager = state.getManager();
        List<Expense> toRemove = manager.getExpenses().stream()
            .filter(exp -> log.getImportId().equals(exp.getImportId()))
            .collect(Collectors.toList());

        ImportRegistry.StatementRecord record = selected.record;
        List<String> fps = new ArrayList<>();
        // Remember which fingerprints belonged to this import so undo can restore them.
        if (record != null) fps.addAll(registry.fingerprintsFor(record.importId));

        manager.executeCommand(new Command() {
            @Override public void execute() {
                for (Expense exp : toRemove) manager.removeExpense(exp);
                state.getImportLogs().remove(log);
                registry.forget(log.getImportId()); // also keeps the folder scan from re-importing it
                saveRegistryQuietly();
            }
            @Override public void undo() {
                // Restoring rows that were already in the ledger: no re-validation.
                for (Expense exp : toRemove) manager.addExpenseUnchecked(exp);
                state.getImportLogs().add(log);
                if (record != null) registry.record(record, fps);
                saveRegistryQuietly();
            }
        });
        try {
            state.saveExpenses();
        } catch (Exception ex) {
            // The registry and history were already updated: put the rows, the history row and
            // the registry entry back (undo re-saves the registry) so memory matches the disk.
            manager.rollbackLastCommand();
            refreshRows();
            showMsg("Couldn't save after removing the import (" + ex.getMessage() + "). Nothing was changed.", true);
            return;
        }
        try {
            state.getStorage().saveImportLogs(new ArrayList<>(state.getImportLogs()));
            registry.save();
        } catch (IOException ex) {
            showMsg("Failed to save after removing the import: " + ex.getMessage(), true);
            return;
        }
        state.requestRefresh();
        refreshRows();
        state.confirmWithUndo("Removed " + log.getSourceFile() + " and its " + toRemove.size() + " transactions");
    }

    private void saveRegistryQuietly() {
        try {
            registry.save();
            state.getStorage().saveImportLogs(new ArrayList<>(state.getImportLogs()));
        } catch (IOException e) {
            System.err.println("Failed to save import registry: " + e.getMessage());
        }
    }

    private StatementParseResult mapCsvManually(File file) {
        try {
            // Same decoding as automatic detection (BOM, Windows-1252), and skip any preamble above the table.
            String text = StatementImporter.readText(file);
            String[] allLines = text.split("\\r?\\n");
            int headerRow = CsvStatementParser.findHeaderRow(allLines);
            String[] lines = Arrays.copyOfRange(allLines, headerRow, allLines.length);
            if (lines.length < 2) return null;
            char delimiter = CsvStatementParser.detectDelimiter(String.join("\n", lines));
            String[] headers = CsvStatementParser.parseHeaders(lines[0], delimiter);
            List<ImportItem> items = showCsvMappingDialog(text, headers, delimiter, lines, headerRow + 1);
            return items == null || items.isEmpty() ? null : new StatementParseResult("CSV", items);
        } catch (IOException e) {
            return null;
        }
    }

    // ------------------------------------------------------------ receipts

    @FXML
    private void handleScanReceipt() {
        ReceiptScanner receiptScanner = state.getReceiptScanner();
        if (!receiptScanner.isTessDataAvailable()) {
            showMsg("Reading receipts needs a language file: put eng.traineddata in ~/.expenseTracker/tessdata/", true);
            return;
        }

        FileChooser fileChooser = new FileChooser();
        fileChooser.setTitle("Choose a photo of a receipt");
        fileChooser.getExtensionFilters().addAll(
            new FileChooser.ExtensionFilter("Image Files", "*.jpg", "*.jpeg", "*.png", "*.bmp", "*.tiff", "*.tif"),
            new FileChooser.ExtensionFilter("All Files", "*.*")
        );
        File file = fileChooser.showOpenDialog(state.getStage());
        if (file == null) return;

        // Use EXIF photo date as fallback, otherwise today (user can edit dates in the review dialog)
        LocalDate exifDate = receiptScanner.extractPhotoDate(file);
        LocalDate fallbackDate = exifDate != null ? exifDate : LocalDate.now();

        // Show overlay spinner
        ProgressIndicator spinner = new ProgressIndicator();
        spinner.setPrefSize(48, 48);
        spinner.setMaxSize(48, 48);
        Label ocrStatusLabel = new Label("Reading the receipt…");
        VBox spinnerBox = new VBox(12, spinner, ocrStatusLabel);
        spinnerBox.setAlignment(Pos.CENTER);
        spinnerBox.getStyleClass().add("busy-box");
        spinnerBox.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        StackPane overlay = new StackPane(spinnerBox);
        overlay.getStyleClass().add("busy-overlay");

        Scene scene = state.getStage().getScene();
        Parent originalRoot = scene.getRoot();
        StackPane wrapper = new StackPane(originalRoot, overlay);
        scene.setRoot(wrapper);

        // Save and restore original close handler
        EventHandler<WindowEvent> originalCloseHandler = state.getStage().getOnCloseRequest();

        CategorizationRules categorizationRules = state.getCategorizationRules();

        Thread ocrThread = new Thread(() -> {
            if (Thread.currentThread().isInterrupted()) return;
            try {
                String ocrText = receiptScanner.performOcr(file);

                if (Thread.currentThread().isInterrupted()) return;
                Platform.runLater(() -> ocrStatusLabel.setText("Finding the items…"));

                List<ImportItem> items = receiptScanner.parseReceipt(ocrText, fallbackDate);
                Double receiptTotal = receiptScanner.extractTotal(ocrText);
                String merchant = receiptScanner.extractMerchant(ocrText);
                if (items.isEmpty() && receiptTotal != null && receiptTotal > 0) {
                    // Couldn't read the lines, but the total is there: offer the receipt as one expense.
                    LocalDate onSlip = ReceiptScanner.extractDate(ocrText);
                    ImportItem whole = new ImportItem(receiptTotal, merchant != null ? merchant : "Receipt",
                        onSlip != null ? onSlip : fallbackDate != null ? fallbackDate : LocalDate.now());
                    whole.setStatus("Uncategorized");
                    items.add(whole);
                }

                // Auto-categorize
                for (ImportItem item : items) {
                    String cat = categorizationRules.categorize(item.getDescription());
                    if (cat != null) {
                        item.setCategory(cat);
                        item.setStatus("Auto-categorized");
                    }
                }

                if (Thread.currentThread().isInterrupted()) return;
                Platform.runLater(() -> {
                    state.getStage().setOnCloseRequest(originalCloseHandler);
                    wrapper.getChildren().clear();
                    scene.setRoot(originalRoot);

                    if (items.isEmpty()) {
                        TextArea text = new TextArea(ocrText);
                        text.setEditable(false);
                        text.setWrapText(true);
                        text.setPrefRowCount(10);
                        new FormDialog(state.getStage(), "No items found on this receipt", "Add it by hand")
                            .note("A sharper, straight-on photo in good light usually works better.")
                            .add(FormDialog.field("What could be read", text))
                            .onSubmit(() -> {
                                Platform.runLater(() -> TransactionDialog.add(state, new TransactionActions(state)));
                                return null;
                            })
                            .show(null);
                        return;
                    }
                    double itemSum = items.stream().mapToDouble(ImportItem::getAmount).sum();
                    if (receiptTotal != null && items.size() > 1 && Math.abs(itemSum - receiptTotal) > 0.01) {
                        showMsg(String.format("Found %d items adding up to %s, but the receipt total is %s. "
                                + "Check the amounts before importing.", items.size(),
                            UIUtils.fmt(itemSum, state.getCurrencySymbol()),
                            UIUtils.fmt(receiptTotal, state.getCurrencySymbol())), true);
                    } else {
                        showMsg("Found " + items.size() + (items.size() == 1 ? " item." : " items."), false);
                    }
                    ImportReviewDialog dialog = new ImportReviewDialog(
                        state.getStage(), items, state.getCategories(), state.getCurrencySymbol(),
                        ocrText, categorizationRules, state.getManager().getExpenses());
                    List<Expense> expenses = dialog.showAndWait();
                    if (expenses != null && !expenses.isEmpty()) {
                        saveLearnedRules(dialog);
                        importExpenses(expenses, file.getName(), "Receipt");
                    }
                });
            } catch (Throwable e) {
                if (Thread.currentThread().isInterrupted()) return;
                String why = e.getMessage() != null ? e.getMessage() : e.toString();
                Platform.runLater(() -> {
                    state.getStage().setOnCloseRequest(originalCloseHandler);
                    wrapper.getChildren().clear();
                    scene.setRoot(originalRoot);
                    showMsg("Couldn't read the receipt: " + why, true);
                });
            }
        });
        ocrThread.setDaemon(true);
        ocrThread.start();
        state.getStage().setOnCloseRequest(e -> {
            ocrThread.interrupt();
            if (originalCloseHandler != null) originalCloseHandler.handle(e);
        });
    }

    @FXML
    private void handleAddRule() {
        TextField keyword = new TextField();
        keyword.setPromptText("e.g. SPAR, UBER, NETFLIX");
        ComboBox<String> category = new ComboBox<>(state.getSortedCategories());
        category.setEditable(true);
        new FormDialog(state.getStage(), "Add a rule", "Add rule")
            .add(FormDialog.field("When the description contains", keyword), FormDialog.field("Put it in", category))
            .onSubmit(() -> {
                String word = keyword.getText().trim(), chosen = category.getEditor().getText().trim();
                if (word.isEmpty()) return "Type a word from the description, such as the shop's name.";
                if (chosen.isEmpty()) return "Choose a category.";
                if (!state.getCategories().contains(chosen)) state.getCategories().add(chosen);
                state.getCategorizationRules().addRule(word, chosen);
                try {
                    state.getStorage().saveCategories(state.getCategories());
                    state.getStorage().saveCategorizationRules(state.getCategorizationRules().getRules());
                } catch (IOException ex) {
                    return "Couldn't save: " + ex.getMessage();
                }
                return null;
            })
            .show(keyword);
        // Sort anything still uncategorised with it right away.
        if (!keyword.getText().isBlank() && state.getCategorizationRules().categorize(keyword.getText()) != null) {
            recategorize(false);
        }
        refresh();
    }

    /** {@code lines} start at the header row; {@code firstDataLine} indexes the rows of {@code text}. */
    private List<ImportItem> showCsvMappingDialog(String text, String[] headers, char delimiter, String[] lines,
                                                  int firstDataLine) {
        List<String> names = Arrays.asList(headers);
        ComboBox<String> date = new ComboBox<>(FXCollections.observableArrayList(names));
        ComboBox<String> amount = new ComboBox<>(FXCollections.observableArrayList(names));
        ComboBox<String> description = new ComboBox<>(FXCollections.observableArrayList(names));
        ComboBox<String> dateFormat = new ComboBox<>(
            FXCollections.observableArrayList(CsvStatementParser.DETECTABLE_DATE_FORMATS));
        dateFormat.setValue("yyyy-MM-dd");
        CheckBox negativeIsExpense = new CheckBox("Negative amounts are money out");
        negativeIsExpense.setSelected(true);

        for (String header : names) {
            String h = header.toLowerCase().trim();
            if (h.contains("date")) date.setValue(header);
            else if (h.contains("amount") || h.contains("debit") || h.contains("value")) amount.setValue(header);
            else if (h.contains("desc") || h.contains("narr") || h.contains("detail") || h.contains("reference")) description.setValue(header);
        }
        // Suggest the date format the rows actually use, as automatic detection would.
        java.util.function.Consumer<String> suggestFormat = column -> {
            int i = names.indexOf(column);
            String detected = i < 0 ? null : CsvStatementParser.detectDateFormat(lines, 1, i, delimiter);
            if (detected != null) dateFormat.setValue(detected);
        };
        suggestFormat.accept(date.getValue());
        date.valueProperty().addListener((obs, old, column) -> suggestFormat.accept(column));

        TextArea preview = new TextArea(String.join("\n", Arrays.asList(lines).subList(0, Math.min(4, lines.length))));
        preview.setEditable(false);
        preview.getStyleClass().add("import-preview");
        preview.setPrefRowCount(4);

        List<ImportItem> items = new ArrayList<>();
        new FormDialog(state.getStage(), "Which column is which?", "Import")
            .width(520)
            .add(FormDialog.field("First rows of the file", preview))
            .row(FormDialog.field("Date", date), FormDialog.field("Date format", dateFormat))
            .row(FormDialog.field("Amount", amount), FormDialog.field("Description", description))
            .add(negativeIsExpense)
            .onSubmit(() -> {
                if (date.getValue() == null || amount.getValue() == null) return "Choose the date and amount columns.";
                items.clear();
                items.addAll(CsvStatementParser.parse(text, delimiter, names.indexOf(date.getValue()), names.indexOf(amount.getValue()), -1,
                    names.indexOf(description.getValue()), -1, dateFormat.getValue(), negativeIsExpense.isSelected(), firstDataLine));
                return items.isEmpty() ? "No transactions could be read with these columns. Check the date format." : null;
            })
            .show(date);
        return items;
    }

    // ------------------------------------------------------------ rules

    @FXML
    private void handleRemoveRule() {
        CategorizationRules.RuleEntry selected = rulesTable.getSelectionModel().getSelectedItem();
        if (selected == null) return;
        state.getCategorizationRules().removeRule(selected.getKeyword());
        try {
            state.getStorage().saveCategorizationRules(state.getCategorizationRules().getRules());
        } catch (IOException ex) {
            showMsg("Failed to save rules: " + ex.getMessage(), true);
        }
        refresh();
    }

    /** Runs the user's rules, then the built-in merchant list, over every uncategorised transaction. */
    @FXML
    private void handleRecategorize() { recategorize(true); }

    private void recategorize(boolean sayIfNothing) {
        int changed = recategorizeUncategorized(state);
        if (changed > 0) {
            try {
                state.saveExpenses();
                state.getStorage().saveCategories(state.getCategories());
            } catch (IOException e) {
                showMsg("Failed to save: " + e.getMessage(), true);
                return;
            }
            state.requestRefresh();
            Toast.show("Categorised " + changed + " transaction" + (changed == 1 ? "" : "s"));
        } else if (sayIfNothing) {
            Toast.show("No uncategorised transactions matched a rule");
        }
    }

    /** Shared with the Transactions screen, which calls it after the user teaches a new rule. */
    static int recategorizeUncategorized(SharedState state) {
        Map<Expense, String> found = categoriesForUncategorized(state);
        found.forEach((expense, category) -> {
            TransactionType.recategorize(expense, category);
            if (!state.getCategories().contains(category)) state.getCategories().add(category);
        });
        return found.size();
    }

    /** The category of what was returned, for a refund that hasn't a real one of its own; null when that isn't certain. */
    private static String refundedCategory(SharedState state, Expense e, java.util.stream.Stream<Expense> ledger) {
        if (!e.isRefund() || !Set.of(TransactionClassifier.UNCATEGORIZED, TransactionClassifier.PAYMENTS).contains(e.getCategory())) return null;
        if (state.getCategorizationRules().categorize(e.getDescription()) != null) return null; // the user has decided
        return TransactionClassifier.refundedCategory(e.getAmount(), e.getDate(), ledger);
    }

    /** What the user's rules, then the built-in merchant list, make of the uncategorised transactions, and what refunds were for. */
    static Map<Expense, String> categoriesForUncategorized(SharedState state) {
        CategorizationRules rules = state.getCategorizationRules();
        Map<Expense, String> found = new java.util.IdentityHashMap<>();
        for (Expense expense : state.getManager().getExpenses()) {
            if (expense.getRecurringId() != null || expense.isExcluded()) continue;
            String bought = refundedCategory(state, expense, state.getManager().getExpenses().stream());
            if (bought != null) {
                found.put(expense, bought);
                continue;
            }
            if (!TransactionClassifier.UNCATEGORIZED.equals(expense.getCategory())) continue;
            String category = rules.categorize(expense.getDescription(), c -> TransactionClassifier.fits(expense, c));
            if (category == null && !expense.isIncome()) category = TransactionClassifier.builtInCategory(expense.getDescription());
            if (category != null && !category.equals(expense.getCategory())) found.put(expense, category);
        }
        return found;
    }

    private void saveLearnedRules(ImportReviewDialog dialog) {
        Map<String, String> learned = dialog.getLearnedRules();
        if (learned.isEmpty()) return;
        CategorizationRules categorizationRules = state.getCategorizationRules();
        // A correction always wins over an older rule for the same keyword.
        learned.forEach(categorizationRules::addRule);
        try {
            state.getStorage().saveCategorizationRules(categorizationRules.getRules());
        } catch (IOException ex) {
            System.err.println("Failed to save learned rules: " + ex.getMessage());
        }
        refresh();
    }

    /** Commits receipt line items reviewed in {@link ImportReviewDialog}. */
    private void importExpenses(List<Expense> expenses, String sourceFile, String sourceType) {
        String importId = "IMP-" + UUID.randomUUID();
        for (Expense exp : expenses) exp.setImportId(importId);

        ExpenseManager manager = state.getManager();
        ImportLog log = new ImportLog(importId, LocalDateTime.now(), sourceFile, sourceType, expenses.size());
        manager.executeCommand(new Command() {
            @Override public void execute() {
                manager.addExpenses(expenses);
                state.getImportLogs().add(log);
            }
            @Override public void undo() {
                for (Expense e : expenses) manager.removeExpense(e);
                state.getImportLogs().remove(log);
                saveRegistryQuietly();
            }
        });
        try {
            state.saveExpenses();
        } catch (IOException ex) {
            manager.rollbackLastCommand();
            showMsg("Failed to save imported items: " + ex.getMessage(), true);
            return;
        }
        try {
            state.getStorage().saveCategories(state.getCategories());
            state.getStorage().saveImportLogs(new ArrayList<>(state.getImportLogs()));
        } catch (IOException ex) {
            showMsg("Items saved, but categories or history couldn't be saved: " + ex.getMessage(), true);
        }
        state.requestRefresh();
        refreshRows();
        Toast.show("Added " + expenses.size() + " item" + (expenses.size() == 1 ? "" : "s") + " from " + sourceFile);
    }

    private String fmt(double amount) {
        return UIUtils.fmt(amount, state.getCurrencySymbol());
    }

    private void showMsg(String message, boolean isError) {
        UIUtils.showMessage(message, isError, importErrorLabel);
    }
}
