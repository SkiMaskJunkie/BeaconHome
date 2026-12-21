package com.beacon.home;

import java.util.List;

/** Where the selection belongs after the Continue watching row was redrawn with a slightly different list. */
final class CwPlace {
    /**
     * The new position for the title that was at {@code at}: the same title if it's still there, else the nearest one
     * after it that is, else the nearest one before it. -1 only when the row is empty or nothing was selected.
     */
    static int find(List<String> before, int at, List<String> after) {
        if (at < 0 || after.isEmpty()) return -1;
        for (int i = at; i < before.size(); i++) { int n = after.indexOf(before.get(i)); if (n >= 0) return n; }
        for (int i = Math.min(at, before.size()) - 1; i >= 0; i--) { int n = after.indexOf(before.get(i)); if (n >= 0) return n; }
        return Math.min(at, after.size() - 1);
    }

    private CwPlace() {}
}
