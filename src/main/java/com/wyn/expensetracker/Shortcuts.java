package com.wyn.expensetracker;

import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;

/** Keyboard shortcuts written and matched the way the user's platform does it (⌘ on a Mac, Ctrl elsewhere). */
final class Shortcuts {

    static final boolean MAC = System.getProperty("os.name", "").toLowerCase().contains("mac");

    private Shortcuts() {}

    /** "⌘N" on a Mac, "Ctrl+N" elsewhere. */
    static String command(String key) { return command(key, MAC); }

    static String commandShift(String key) { return MAC ? "⇧⌘" + key : "Ctrl+Shift+" + key; }

    static String alt(String key) { return MAC ? "⌥" + key : "Alt+" + key; }

    static String redo() { return MAC ? commandShift("Z") : command("Y"); }

    static String command(String key, boolean mac) { return (mac ? "⌘" : "Ctrl+") + key; }

    /** The key that deletes a selected row: Mac laptops only have what Java calls Backspace. */
    static boolean isDelete(KeyEvent e) {
        return e.getCode() == KeyCode.DELETE || (MAC && e.getCode() == KeyCode.BACK_SPACE);
    }
}
