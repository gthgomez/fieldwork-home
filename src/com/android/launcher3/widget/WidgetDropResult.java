package com.android.launcher3.widget;

/** A provider may omit its result ID. It may never substitute another widget for our request. */
public enum WidgetDropResult {
    IGNORE, ACCEPT, CANCEL;

    public static WidgetDropResult resolve(int ownedId, int returnedId, boolean success) {
        if (ownedId <= 0) {
            return IGNORE;
        }
        return success && (returnedId == -1 || returnedId == ownedId) ? ACCEPT : CANCEL;
    }
}
