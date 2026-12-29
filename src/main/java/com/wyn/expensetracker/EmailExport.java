package com.wyn.expensetracker;

import java.awt.Desktop;
import java.io.File;
import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Gmail exported by Google Takeout. The user's own browser does the exporting, so the app never signs in
 * to anything: it opens the page and picks up the zip once it has been downloaded.
 */
final class EmailExport {
    /** Google's export page with everything but Mail left out. */
    static final String PAGE = "https://takeout.google.com/settings/takeout/custom/gmail";

    private EmailExport() {}

    static File downloads() { return new File(System.getProperty("user.home"), "Downloads"); }

    /** Identifies a file as it is now, so that it's only read again when it has changed. */
    static String key(File f) { return f.getName() + "|" + f.length() + "|" + f.lastModified(); }

    /**
     * Exports waiting on this computer, oldest first.
     *
     * @param since     when the user asked for an export, or 0 if they never did: Downloads is only looked at from then on
     * @param statements the statements folder, where any exported email is meant for the app; may be null
     */
    static List<File> find(File downloads, long since, File statements) {
        List<File> found = new ArrayList<>();
        // File times can be rounded down to the second or two.
        if (since > 0) {
            for (File f : files(downloads)) if (isTakeout(f)) found.add(f);
            // Safari unpacks a download by itself, which leaves Takeout/Mail/All mail.mbox.
            for (File folder : folders(downloads)) {
                if (!folder.getName().toLowerCase(Locale.ROOT).startsWith("takeout")) continue;
                for (File inner : folders(folder)) for (File f : files(inner)) if (f.getName().toLowerCase(Locale.ROOT).endsWith(".mbox")) found.add(f);
            }
            found.removeIf(f -> f.lastModified() < since - 2000);
        }
        if (statements != null && !statements.equals(downloads)) {
            for (File f : files(statements)) if (isTakeout(f) || MailReader.isMail(f) && !isZip(f)) found.add(f);
        }
        // Firefox reserves the name with an empty file while it downloads.
        found.removeIf(f -> f.length() == 0 || new File(f.getPath() + ".part").exists());
        found.sort(Comparator.comparingLong(File::lastModified));
        return found;
    }

    private static File[] files(File folder) {
        File[] files = folder == null ? null : folder.listFiles(File::isFile);
        return files == null ? new File[0] : files;
    }

    private static File[] folders(File folder) {
        File[] folders = folder.listFiles(File::isDirectory);
        return folders == null ? new File[0] : folders;
    }

    private static boolean isZip(File f) { return f.getName().toLowerCase(Locale.ROOT).endsWith(".zip"); }

    private static boolean isTakeout(File f) { return isZip(f) && f.getName().toLowerCase(Locale.ROOT).startsWith("takeout-"); }

    /** Opens the page in the user's browser. {@code failed} is told, on another thread, when there isn't one. */
    static void openPage(Consumer<Exception> failed) {
        // Not on the JavaFX thread, which AWT can block.
        Thread t = new Thread(() -> {
            try {
                Desktop.getDesktop().browse(URI.create(PAGE));
            } catch (Exception e) {
                failed.accept(e);
            }
        }, "open-browser");
        t.setDaemon(true);
        t.start();
    }
}
