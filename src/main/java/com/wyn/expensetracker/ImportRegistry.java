package com.wyn.expensetracker;

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Remembers what has already been imported so the same statement — or the same
 * transaction appearing in two overlapping statements — is never counted twice.
 *
 * Keeps these per profile directory:
 *  - statements.txt:   one summary per imported file (hash, period, balances, reconciliation)
 *  - fingerprints.txt: one line per imported transaction fingerprint → import id
 *  - auto_import.txt:  the folder that is scanned for new statements on startup
 *  - email_export.txt: when an email export was last asked for, then the exports already read
 *  - email_receipts.txt: emails used as a receipt (with the file it became), or turned down as one
 *  - dismissed.txt:    hashes of files the user removed, so the folder scan doesn't bring them back
 *  - dismissed_fingerprints.txt: transactions of removed imports, so the folder scan doesn't
 *                      bring them back from a second copy (re-downloaded PDF, CSV of the same period)
 */
public class ImportRegistry {

    /** Summary of one imported statement file, shown on the Import and Overview screens. */
    public static class StatementRecord {
        public final String importId;
        public final String fileHash;
        public final String fileName;
        public final String bank;
        public final String account;
        public final LocalDate periodStart;
        public final LocalDate periodEnd;
        public final Double openingBalance;
        public final Double closingBalance;
        public final boolean reconciled;
        public final int transactionCount;
        public final LocalDateTime importedAt;

        public StatementRecord(String importId, String fileHash, String fileName, String bank, String account,
                               LocalDate periodStart, LocalDate periodEnd, Double openingBalance,
                               Double closingBalance, boolean reconciled, int transactionCount,
                               LocalDateTime importedAt) {
            this.importId = importId;
            this.fileHash = fileHash;
            this.fileName = fileName;
            this.bank = bank;
            this.account = account;
            this.periodStart = periodStart;
            this.periodEnd = periodEnd;
            this.openingBalance = openingBalance;
            this.closingBalance = closingBalance;
            this.reconciled = reconciled;
            this.transactionCount = transactionCount;
            this.importedAt = importedAt;
        }

        /** Latest date this statement covers (period end, else import date). */
        public LocalDate coverageEnd() {
            return periodEnd != null ? periodEnd : importedAt.toLocalDate();
        }
    }

    private final Path dir;
    private final List<StatementRecord> statements = new ArrayList<>();
    private final Map<String, String> fingerprints = new HashMap<>(); // fingerprint -> importId
    private final Set<String> dismissedHashes = new HashSet<>();
    private final Set<String> dismissedFingerprints = new HashSet<>();
    private final Set<String> emailsRead = new LinkedHashSet<>();
    private long emailAskedFor;
    /** Email id to the receipt file made from it, or "" when the user didn't want it. */
    private final Map<String, String> emailReceipts = new LinkedHashMap<>();
    private String autoImportFolder;
    /** Set when a file exists but couldn't be read: saving would overwrite real history with nothing. */
    private boolean loadFailed;

    /** Immutable copy of what's been imported, safe to read from a background thread. */
    public static final class Snapshot {
        final Set<String> fileHashes;
        final Set<String> fingerprints;
        final Set<String> dismissed;
        final Set<String> dismissedFingerprints;

        Snapshot(Set<String> fileHashes, Set<String> fingerprints, Set<String> dismissed,
                 Set<String> dismissedFingerprints) {
            this.fileHashes = fileHashes;
            this.fingerprints = fingerprints;
            this.dismissed = dismissed;
            this.dismissedFingerprints = dismissedFingerprints;
        }
    }

    public ImportRegistry(String profileDir) {
        this.dir = Path.of(profileDir);
    }

    // ------------------------------------------------------------ queries

    public List<StatementRecord> getStatements() {
        List<StatementRecord> sorted = new ArrayList<>(statements);
        sorted.sort(Comparator.comparing(StatementRecord::coverageEnd).reversed());
        return sorted;
    }

    public boolean isFileImported(String fileHash) {
        return fileHash != null && statements.stream().anyMatch(s -> fileHash.equals(s.fileHash));
    }

    public boolean isKnownFingerprint(String fp) {
        return fp != null && fingerprints.containsKey(fp);
    }

    /** The most recent statement with a known closing balance, or null. */
    public StatementRecord latestWithBalance() {
        return statements.stream()
            .filter(s -> s.closingBalance != null)
            .max(Comparator.comparing(StatementRecord::coverageEnd))
            .orElse(null);
    }

    public String getAutoImportFolder() { return autoImportFolder; }

    public boolean isLoadFailed() { return loadFailed; }

    public boolean isDismissed(String fileHash) { return fileHash != null && dismissedHashes.contains(fileHash); }

    public Snapshot snapshot() {
        Set<String> hashes = new HashSet<>();
        for (StatementRecord r : statements) hashes.add(r.fileHash);
        return new Snapshot(Set.copyOf(hashes), Set.copyOf(fingerprints.keySet()), Set.copyOf(dismissedHashes),
            Set.copyOf(dismissedFingerprints));
    }

    public List<String> fingerprintsFor(String importId) {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, String> e : fingerprints.entrySet()) {
            if (e.getValue().equals(importId)) out.add(e.getKey());
        }
        return out;
    }

    // ------------------------------------------------------------ updates

    /**
     * Records an import. Only the fingerprints of transactions this import actually added
     * should be passed; a fingerprint already owned by an earlier import stays with it.
     */
    public void record(StatementRecord statement, Collection<String> newFingerprints) {
        statements.add(statement);
        for (String fp : newFingerprints) {
            if (fp != null) fingerprints.putIfAbsent(fp, statement.importId);
        }
        dismissedHashes.remove(statement.fileHash);
        dismissedFingerprints.removeAll(newFingerprints);
    }

    /**
     * Forgets an import the user removed (or undid). Its file and its transactions are
     * remembered as dismissed so the watched-folder scan doesn't silently bring them back,
     * not even from another copy of the statement; importing it by hand clears that.
     */
    public void forget(String importId) {
        for (StatementRecord r : statements) {
            if (r.importId.equals(importId) && r.fileHash != null) dismissedHashes.add(r.fileHash);
        }
        dismissedFingerprints.addAll(fingerprintsFor(importId));
        purge(importId);
    }

    /** Drops an import's records without dismissing its file (used to rebuild after data loss). */
    public void purge(String importId) {
        statements.removeIf(s -> s.importId.equals(importId));
        fingerprints.values().removeIf(id -> id.equals(importId));
    }

    public void undismiss(String fileHash) {
        dismissedHashes.remove(fileHash);
    }

    public void setAutoImportFolder(String folder) {
        this.autoImportFolder = folder == null || folder.isBlank() ? null : folder;
    }

    /** When the user last asked Google for an export (epoch milliseconds), or 0. */
    long getEmailAskedFor() { return emailAskedFor; }

    /** Downloads made after the first request stay of interest: Google can send an export every month. */
    void askedForEmail(long when) { if (emailAskedFor == 0) emailAskedFor = when; }

    boolean isEmailRead(String key) { return emailsRead.contains(key); }

    void emailRead(String key) { emailsRead.add(key); }

    /** Reads this export again next time. */
    void emailUnread(String key) { emailsRead.remove(key); }

    void receiptAttached(String email, String file) { emailReceipts.put(email, file); }

    void receiptDeclined(String email) { emailReceipts.put(email, ""); }

    /** As if this email was never looked at, for when the import it was found for is undone. */
    void receiptForgotten(String email) { emailReceipts.remove(email); }

    /** The user took this receipt off its payment, so it mustn't come back by itself. */
    void receiptFileRemoved(String file) { emailReceipts.replaceAll((email, f) -> f.equals(file) ? "" : f); }

    /** Emails that are the receipt of one of {@code ledger}'s payments, and with {@code declined} also those turned down. */
    Set<String> usedEmails(Collection<Expense> ledger, boolean declined) {
        Set<String> files = new HashSet<>(), used = new HashSet<>();
        for (Expense e : ledger) if (e.getReceiptPath() != null) files.add(e.getReceiptPath());
        emailReceipts.forEach((email, file) -> { if (file.isEmpty() ? declined : files.contains(file)) used.add(email); });
        return used;
    }

    // ------------------------------------------------------------ fingerprints

    /**
     * Stable identity for a transaction. When the statement prints a running balance,
     * date + direction + amount + balance is unique for the account, so two genuine
     * identical R8 fees on the same day stay distinct while a re-imported line matches.
     * Without a balance, an occurrence counter within the file does the same job.
     */
    /** One account, by its last digits: banks rename products ("Easy Account") between statements. */
    static String accountKey(String bank, String label) {
        String text = label == null ? "" : label;
        String digits = text.replaceAll("\\D", "");
        return bank + ":" + (digits.isEmpty() ? text : digits);
    }

    public static void assignFingerprints(List<ImportItem> items, String accountKey) {
        Map<String, Integer> seen = new HashMap<>();
        for (ImportItem item : items) {
            String core = item.getDate() + "|" + (item.isCredit() ? "C" : "D") + "|"
                + String.format(Locale.ROOT, "%.2f", item.getAmount());
            String base = (accountKey == null ? "" : accountKey) + "|" + core;
            String fp;
            if (item.getBalance() != null) {
                // The running balance pins the line down on its own, so the same transaction
                // matches whether it came from the PDF or a CSV export of the same account.
                fp = "B|" + core + "|" + String.format(Locale.ROOT, "%.2f", item.getBalance());
            } else {
                String desc = item.getDescription() == null ? "" : item.getDescription().toLowerCase()
                    .replaceAll("[^a-z0-9]", "");
                String key = base + "|" + desc;
                int n = seen.merge(key, 1, Integer::sum);
                fp = key + "#" + n;
            }
            item.setFingerprint(fp);
        }
    }

    public static String sha256(File file) throws IOException {
        try (InputStream in = Files.newInputStream(file.toPath())) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[65536];
            int r;
            while ((r = in.read(buf)) > 0) md.update(buf, 0, r);
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    // ------------------------------------------------------------ persistence

    public void load() {
        statements.clear();
        fingerprints.clear();
        dismissedHashes.clear();
        dismissedFingerprints.clear();
        autoImportFolder = null;
        emailsRead.clear();
        emailReceipts.clear();
        emailAskedFor = 0;
        loadFailed = false;
        for (String line : readLines("statements.txt")) {
            String[] f = line.split("\\|", -1);
            if (f.length < 12) continue;
            try {
                statements.add(new StatementRecord(f[0], f[1], f[2], f[3], emptyToNull(f[4]),
                    parseDate(f[5]), parseDate(f[6]), parseDouble(f[7]), parseDouble(f[8]),
                    Boolean.parseBoolean(f[9]), Integer.parseInt(f[10]), LocalDateTime.parse(f[11])));
            } catch (RuntimeException e) {
                System.err.println("Skipping bad statement record: " + line);
            }
        }
        for (String line : readLines("fingerprints.txt")) {
            int tab = line.lastIndexOf('\t');
            if (tab > 0) fingerprints.put(line.substring(0, tab), line.substring(tab + 1));
        }
        List<String> auto = readLines("auto_import.txt");
        if (!auto.isEmpty()) setAutoImportFolder(auto.get(0).trim());
        List<String> email = readLines("email_export.txt");
        if (!email.isEmpty()) {
            try {
                emailAskedFor = Long.parseLong(email.get(0).trim());
            } catch (NumberFormatException e) {
                System.err.println("Skipping bad email export date: " + email.get(0));
            }
            emailsRead.addAll(email.subList(1, email.size()));
        }
        for (String line : readLines("email_receipts.txt")) {
            int bar = line.indexOf('|');
            if (bar > 0) emailReceipts.put(line.substring(0, bar), line.substring(bar + 1));
        }
        for (String line : readLines("dismissed.txt")) dismissedHashes.add(line.trim());
        for (String line : readLines("dismissed_fingerprints.txt")) dismissedFingerprints.add(line);
    }

    public void save() throws IOException {
        if (loadFailed) {
            throw new IOException("Import history couldn't be read earlier, so it wasn't overwritten. Restart the app to retry.");
        }
        List<String> st = new ArrayList<>();
        for (StatementRecord s : statements) {
            st.add(String.join("|", s.importId, s.fileHash, clean(s.fileName), clean(s.bank), clean(nz(s.account)),
                nz(s.periodStart), nz(s.periodEnd), nz(s.openingBalance), nz(s.closingBalance),
                String.valueOf(s.reconciled), String.valueOf(s.transactionCount), s.importedAt.toString()));
        }
        writeLines("statements.txt", st);
        List<String> fp = new ArrayList<>();
        for (Map.Entry<String, String> e : fingerprints.entrySet()) fp.add(e.getKey() + "\t" + e.getValue());
        writeLines("fingerprints.txt", fp);
        writeLines("auto_import.txt", autoImportFolder == null ? List.of() : List.of(autoImportFolder));
        List<String> email = new ArrayList<>(List.of(String.valueOf(emailAskedFor)));
        email.addAll(emailsRead);
        writeLines("email_export.txt", email);
        List<String> used = new ArrayList<>();
        emailReceipts.forEach((id, file) -> used.add(id + "|" + clean(file)));
        writeLines("email_receipts.txt", used);
        writeLines("dismissed.txt", new ArrayList<>(dismissedHashes));
        writeLines("dismissed_fingerprints.txt", new ArrayList<>(dismissedFingerprints));
    }

    private List<String> readLines(String name) {
        Path p = dir.resolve(name);
        if (!Files.exists(p)) return List.of();
        try {
            List<String> out = new ArrayList<>();
            for (String l : Files.readAllLines(p, StandardCharsets.UTF_8)) if (!l.isBlank()) out.add(l);
            return out;
        } catch (IOException e) {
            // Locked by antivirus/OneDrive, etc. Don't treat it as "nothing imported yet".
            System.err.println("Failed to read " + p + ": " + e.getMessage());
            loadFailed = true;
            return List.of();
        }
    }

    private void writeLines(String name, List<String> lines) throws IOException {
        Files.createDirectories(dir);
        Path target = dir.resolve(name);
        Path tmp = dir.resolve(name + ".tmp");
        try (BufferedWriter w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
            for (String l : lines) {
                w.write(l);
                w.newLine();
            }
        }
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private static String clean(String s) {
        return s == null ? "" : s.replace("|", "/").replace("\n", " ").replace("\r", " ");
    }

    private static String nz(Object o) { return o == null ? "" : o.toString(); }
    private static String emptyToNull(String s) { return s == null || s.isEmpty() ? null : s; }
    private static LocalDate parseDate(String s) { return s.isEmpty() ? null : LocalDate.parse(s); }
    private static Double parseDouble(String s) { return s.isEmpty() ? null : Double.valueOf(s); }
}
