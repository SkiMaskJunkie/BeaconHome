package com.beacon.home;

import java.util.List;

/** Where the selection belongs after the Continue watching row was redrawn with a slightly different list. */
final class CwPlace {
    /**
     * The new position for the title that was at {@code at}: the same title if it's still there, else the same show at
     * another episode, else the nearest title after it that is still there, else the nearest one before it. -1 only when
     * the row is empty or nothing was selected. The show lists name the show at each position of the other two.
     */
    static int find(List<String> before, List<String> showsBefore, int at, List<String> after, List<String> showsAfter) {
        if (at < 0 || after.isEmpty()) return -1;
        if (at < before.size()) {
            int n = after.indexOf(before.get(at));
            if (n < 0) n = showsAfter.indexOf(showsBefore.get(at));
            if (n >= 0) return n;
        }
        for (int i = at + 1; i < before.size(); i++) { int n = after.indexOf(before.get(i)); if (n >= 0) return n; }
        for (int i = Math.min(at, before.size()) - 1; i >= 0; i--) { int n = after.indexOf(before.get(i)); if (n >= 0) return n; }
        return Math.min(at, after.size() - 1);
    }

    private CwPlace() {}
}
