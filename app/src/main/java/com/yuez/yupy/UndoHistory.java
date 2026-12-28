package com.yuez.yupy;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Per-tab undo/redo history for the editor.
 *
 * Every text change must go through here:
 * - manual typing via beginTypingEdit/commitTypingSnapshot (grouped),
 * - every programmatic edit (snippet insert, AI apply, paste, cut,
 *   find/replace, comment toggle, completion, symbol bar, quick fix)
 *   via pushProgrammatic before the change, one step per operation.
 *
 * Invariants: undo restores the exact pre-edit text/selection, redo
 * reapplies it, and any new edit clears the redo stack. Each tab owns
 * one instance, so histories never leak across tabs.
 *
 * Storage is incremental: the stack top is a full snapshot, every
 * older entry is a prefix/suffix diff against the entry above it
 * (typing snapshots differ by a few chars, so 100 steps of a large
 * file no longer pin ~100 full copies). Popping reconstructs the
 * next entry to full from the popped text.
 * Entry layout: {textOrMiddle, selStart, selEnd, prefix, suffix};
 * prefix < 0 means full text.
 */
final class UndoHistory {
    static final int MAX_STEPS = 100;
    // Total stored chars per stack (diff middles + top full text).
    static final long MAX_CHARS = 12_000_000L;
    static final long GROUP_MS = 800;
    /** Inserts/deletes at least this long are their own undo step. */
    static final int BIG_EDIT = 8;

    private final Deque<String[]> undo = new ArrayDeque<>();
    private final Deque<String[]> redo = new ArrayDeque<>();
    private long lastTypingPushAt;

    boolean canUndo() {
        return !undo.isEmpty();
    }

    boolean canRedo() {
        return !redo.isEmpty();
    }

    int undoSize() {
        return undo.size();
    }

    int redoSize() {
        return redo.size();
    }

    private static String[] snap(String text, int selStart, int selEnd) {
        return new String[]{text, String.valueOf(selStart),
                String.valueOf(selEnd), "-1", "0"};
    }

    private static boolean isFull(String[] e) {
        return Integer.parseInt(e[3]) < 0;
    }

    /** Convert a full entry into a diff against the newer text. */
    private static void diffify(String[] entry, String newer) {
        if (!isFull(entry)) return;
        String old = entry[0];
        int maxPrefix = Math.min(old.length(), newer.length());
        int prefix = 0;
        while (prefix < maxPrefix
                && old.charAt(prefix) == newer.charAt(prefix)) prefix++;
        int maxSuffix = Math.min(old.length() - prefix,
                newer.length() - prefix);
        int suffix = 0;
        while (suffix < maxSuffix && old.charAt(old.length() - 1 - suffix)
                == newer.charAt(newer.length() - 1 - suffix)) suffix++;
        entry[0] = old.substring(prefix, old.length() - suffix);
        entry[3] = String.valueOf(prefix);
        entry[4] = String.valueOf(suffix);
    }

    /** Reconstruct a diff entry to full using the newer text. */
    private static void materialise(String[] entry, String newer) {
        if (isFull(entry)) return;
        int prefix = Integer.parseInt(entry[3]);
        int suffix = Integer.parseInt(entry[4]);
        entry[0] = newer.substring(0, prefix) + entry[0]
                + newer.substring(newer.length() - suffix);
        entry[3] = "-1";
        entry[4] = "0";
    }

    private static void cap(Deque<String[]> stack) {
        while (stack.size() > MAX_STEPS) stack.removeLast();
        long chars = 0;
        for (String[] s : stack) chars += s[0].length();
        while (chars > MAX_CHARS && stack.size() > 1) {
            chars -= stack.removeLast()[0].length();
        }
    }

    private static void push(Deque<String[]> stack, String text,
                             int selStart, int selEnd) {
        String[] top = stack.peek();
        if (top != null && isFull(top) && top[0].length() == text.length()
                && top[0].equals(text)) {
            // vc374: same text, newer cursor -- keep the
            // newest selection for the restore.
            top[1] = String.valueOf(selStart);
            top[2] = String.valueOf(selEnd);
            return;
        }
        if (top != null) diffify(top, text);
        stack.push(snap(text, selStart, selEnd));
        cap(stack);
    }

    /**
     * Record the pre-edit state for one programmatic edit. Call before
     * changing the text. Ends any typing group so the next keystroke
     * starts its own step instead of merging across this edit.
     */
    void pushProgrammatic(String text, int selStart, int selEnd) {
        redo.clear();
        lastTypingPushAt = 0;
        push(undo, text, selStart, selEnd);
    }

    /**
     * A manual edit (typing, IME, keyboard paste/delete) is about to be
     * applied. Always clears redo. Returns true when the caller must
     * reconstruct the pre-edit text and commit it as a snapshot;
     * false means this keystroke merges into the current typing group
     * whose snapshot is already on the stack.
     */
    // Insert length/newline flags, not the inserted String
    // (293 hot-path): the watcher used to copy every
    // keystroke's text just so this could measure it.
    boolean beginTypingEdit(long now, int insertedLen,
            boolean insertedNewline, String deleted) {
        redo.clear();
        boolean boundary = insertedNewline || deleted.contains("\n")
                || insertedLen >= BIG_EDIT
                || deleted.length() >= BIG_EDIT;
        boolean ownStep = boundary || now - lastTypingPushAt > GROUP_MS;
        // A boundary edit also ends the group: the next keystroke
        // starts a fresh step instead of merging across it.
        if (ownStep) lastTypingPushAt = boundary ? 0 : now;
        return ownStep;
    }

    void commitTypingSnapshot(String beforeText, int selStart, int selEnd) {
        push(undo, beforeText, selStart, selEnd);
    }

    /** Returns the snapshot to restore, or null when nothing to undo. */
    String[] undo(String currentText, int selStart, int selEnd) {
        if (undo.isEmpty()) return null;
        push(redo, currentText, selStart, selEnd);
        lastTypingPushAt = 0;
        String[] top = undo.pop();
        // Top is full by construction; the next entry is a diff
        // against it and must be materialised before it becomes top.
        String[] next = undo.peek();
        if (next != null) materialise(next, top[0]);
        return top;
    }

    /** Returns the snapshot to restore, or null when nothing to redo. */
    String[] redo(String currentText, int selStart, int selEnd) {
        if (redo.isEmpty()) return null;
        push(undo, currentText, selStart, selEnd);
        lastTypingPushAt = 0;
        String[] top = redo.pop();
        String[] next = redo.peek();
        if (next != null) materialise(next, top[0]);
        return top;
    }
}
