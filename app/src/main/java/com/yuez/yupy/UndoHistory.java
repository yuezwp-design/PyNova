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
 */
final class UndoHistory {
    static final int MAX_STEPS = 100;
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
                String.valueOf(selEnd)};
    }

    private static void cap(Deque<String[]> stack) {
        while (stack.size() > MAX_STEPS) stack.removeLast();
    }

    /**
     * Record the pre-edit state for one programmatic edit. Call before
     * changing the text. Ends any typing group so the next keystroke
     * starts its own step instead of merging across this edit.
     */
    void pushProgrammatic(String text, int selStart, int selEnd) {
        redo.clear();
        lastTypingPushAt = 0;
        String[] top = undo.peek();
        if (top != null && top[0].equals(text)) return;
        undo.push(snap(text, selStart, selEnd));
        cap(undo);
    }

    /**
     * A manual edit (typing, IME, keyboard paste/delete) is about to be
     * applied. Always clears redo. Returns true when the caller must
     * reconstruct the pre-edit text and commit it as a snapshot;
     * false means this keystroke merges into the current typing group
     * whose snapshot is already on the stack.
     */
    boolean beginTypingEdit(long now, String inserted, String deleted) {
        redo.clear();
        boolean boundary = inserted.contains("\n") || deleted.contains("\n")
                || inserted.length() >= BIG_EDIT
                || deleted.length() >= BIG_EDIT;
        boolean ownStep = boundary || now - lastTypingPushAt > GROUP_MS;
        // A boundary edit also ends the group: the next keystroke
        // starts a fresh step instead of merging across it.
        if (ownStep) lastTypingPushAt = boundary ? 0 : now;
        return ownStep;
    }

    void commitTypingSnapshot(String beforeText, int selStart, int selEnd) {
        String[] top = undo.peek();
        if (top != null && top[0].equals(beforeText)) return;
        undo.push(snap(beforeText, selStart, selEnd));
        cap(undo);
    }

    /** Returns the snapshot to restore, or null when nothing to undo. */
    String[] undo(String currentText, int selStart, int selEnd) {
        if (undo.isEmpty()) return null;
        redo.push(snap(currentText, selStart, selEnd));
        cap(redo);
        lastTypingPushAt = 0;
        return undo.pop();
    }

    /** Returns the snapshot to restore, or null when nothing to redo. */
    String[] redo(String currentText, int selStart, int selEnd) {
        if (redo.isEmpty()) return null;
        undo.push(snap(currentText, selStart, selEnd));
        cap(undo);
        lastTypingPushAt = 0;
        return redo.pop();
    }
}
