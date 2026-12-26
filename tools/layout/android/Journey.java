package local.fixture.review;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/** Test APK only. No exported activity, services, permissions, model access or arbitrary command input. */
public final class Journey extends Instrumentation {
    private String stage;
    private int assertions;
    private UiAutomation ui;
    private static final String TARGET = "app.lawnchair.play.layout.debug";

    @Override public void onCreate(Bundle arguments) {
        stage = arguments.getString("stage", "cancel");
        start();
    }

    private void require(boolean value, String label) {
        if (!value) throw new AssertionError(label);
        assertions++;
        Bundle b = new Bundle();
        b.putString("stream", "\nPASS " + label + "\n");
        sendStatus(1, b);
    }

    private void flatten(AccessibilityNodeInfo node, List<AccessibilityNodeInfo> nodes) {
        if (node == null) return;
        nodes.add(node);
        for (int i = 0; i < node.getChildCount(); i++) flatten(node.getChild(i), nodes);
    }

    private List<AccessibilityNodeInfo> nodes() {
        List<AccessibilityNodeInfo> result = new ArrayList<>();
        AccessibilityNodeInfo root = ui.getRootInActiveWindow();
        if (root != null && TARGET.contentEquals(String.valueOf(root.getPackageName()))) flatten(root, result);
        return result;
    }

    private static AccessibilityNodeInfo button(AccessibilityNodeInfo n) {
        while (n != null && !n.isClickable()) n = n.getParent();
        return n;
    }

    private AccessibilityNodeInfo find(String label, boolean click, boolean scroll) {
        long deadline = SystemClock.elapsedRealtime() + 180000;
        String visible = "";
        while (SystemClock.elapsedRealtime() < deadline) {
            List<AccessibilityNodeInfo> list = nodes();
            AccessibilityNodeInfo scroller = null;
            StringBuilder text = new StringBuilder();
            for (AccessibilityNodeInfo n : list) {
                String value = String.valueOf(n.getText());
                if (!value.equals("null")) text.append(value).append(" / ");
                if (n.isScrollable() && n.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN)) scroller = n;
                if (!n.isVisibleToUser()) continue;
                if (click ? label.equals(value) : value.contains(label)) {
                    AccessibilityNodeInfo action = click ? button(n) : n;
                    if (action != null && action.isEnabled()) return action;
                }
            }
            visible = text.toString();
            if (scroll && scroller != null) scroller.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
            SystemClock.sleep(600);
        }
        throw new AssertionError("Missing " + label + " in synthetic UI " + visible);
    }

    private void tap(String label, boolean scroll) {
        require(find(label, true, scroll).performAction(AccessibilityNodeInfo.ACTION_CLICK), label);
        SystemClock.sleep(750);
    }

    private void capture(String name) throws Exception {
        try (FileOutputStream out = new FileOutputStream(new File(getTargetContext().getFilesDir(), "test-" + name + ".png"))) {
            require(ui.takeScreenshot().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out), "screenshot " + name);
        }
    }

    private int count(String where) {
        File file = getTargetContext().getDatabasePath("preferences");
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(), null, SQLiteDatabase.OPEN_READONLY);
             Cursor c = db.rawQuery("SELECT COUNT(*) FROM FolderItems JOIN Folders ON FolderItems.folderId=Folders.id WHERE " + where, null)) {
            if (!c.moveToFirst()) throw new AssertionError("missing count");
            return c.getInt(0);
        }
    }

    private void verifyRows() {
        require(count("title='School' AND item_info LIKE 'local.fixture.catalog/%Item1#%'") == 1, "Classroom in School");
        require(count("title='Work' AND item_info LIKE 'local.fixture.catalog/%Item3#%'") == 1, "Slack in Work");
        require(count("title='Work' AND item_info LIKE 'local.fixture.catalog/%Item4#%'") == 1, "Outlook in Work");
        require(count("item_info LIKE 'local.fixture.catalog/%Item0#%'") == 0, "Teams unchanged");
    }

    // Run these against the installed debug DEX. Android libcore and desktop java.util.regex
    // differ on literal closing delimiters. A desktop JVM round trip cannot detect that.
    private void verifyFormats() throws Exception {
        ClassLoader loader = getTargetContext().getClassLoader();
        Class<?> exchange = Class.forName("app.lawnchair.layout.core.Exchange", true, loader);
        require(exchange.getField("Companion").get(null) != null, "exchange regex initialized on Android");
        Class<?> recipe = Class.forName("app.lawnchair.layout.core.Recipe", true, loader);
        Object codec = recipe.getField("Companion").get(null);
        java.lang.reflect.Method decode = codec.getClass().getMethod("decode", String.class);
        String json = "{\"v\":1,\"accent\":\"d63847\",\"blackDrawer\":true,\"labels\":100}";
        Object value = decode.invoke(codec, json);
        require(json.equals(recipe.getMethod("encode").invoke(value)), "style round trip on Android");
        for (String invalid : new String[] {json.substring(0, json.length() - 1), json + "}", json.replace("100", "190")}) {
            boolean rejected = false;
            try {
                decode.invoke(codec, invalid);
            } catch (java.lang.reflect.InvocationTargetException e) {
                rejected = e.getCause() instanceof IllegalStateException
                        || e.getCause() instanceof IllegalArgumentException;
            }
            require(rejected, "invalid style refused");
        }
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            require(Build.FINGERPRINT.startsWith("Android/sdk_phone64_x86_64/emu64x:15/")
                    || Build.FINGERPRINT.startsWith("Android/sdk_phone_x86/generic_x86:8.0.0/"), "disposable AOSP emulator");
            require(TARGET.equals(getTargetContext().getPackageName()), "debug identity");
            require(getTargetContext().getPackageManager().getPackageInfo("local.fixture.catalog", 1).activities.length == 201, "200 aliases");
            if (stage.equals("formats")) {
                verifyFormats();
                result.putString("stream", "\nPASS stage formats assertions=" + assertions + "\n");
                finish(Activity.RESULT_OK, result);
                return;
            }
            Intent settings = new Intent(Intent.ACTION_VIEW, Uri.parse("lawnchair://settings/app-drawer"))
                    .setClassName(TARGET, "app.lawnchair.ui.preferences.PreferenceActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            Activity drawerSettings = startActivitySync(settings);
            require(drawerSettings != null && TARGET.equals(drawerSettings.getPackageName()), "settings opened");
            ui = getUiAutomation();
            require(ui != null && ui.getServiceInfo() != null, "UI automation connected");
            // Avoid scrolling a still-loading settings page past the first action.
            find("App drawer", false, false);
            tap("Describe a layout", false);
            find("Layout editor", false, false);
            if (stage.equals("undo")) {
                verifyRows();
                tap("Undo", true);
                find("Undo Drawer changes?", false, false);
                tap("Undo", false);
                find("Undone and verified", false, false);
                require(count("1") == 0, "cold restart undo restored original memberships");
                capture("undo");
            } else {
                require(count("1") == 0, "fresh empty manual drawer");
                tap("Use example", true);
                tap("Preview", true);
                find("1 locked", false, true);
                require(count("1") == 0, "preview has no write");
                capture("preview");
                if (stage.equals("cancel")) {
                    tap("Cancel", false);
                    // The title survives a restored scroll position. The row may be offscreen.
                    find("App drawer", false, false);
                    require(count("1") == 0, "cancel has no write");
                } else if (stage.equals("apply")) {
                    tap("Apply Drawer", false);
                    tap("Apply", false);
                    find("Saved and verified", false, false);
                    verifyRows();
                    capture("applied");
                } else throw new AssertionError("unknown stage");
            }
            result.putString("stream", "\nPASS stage " + stage + " assertions=" + assertions + "\n");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable t) {
            result.putString("stream", "\nFAIL stage " + stage + " assertions=" + assertions + " " + t + " cause=" + t.getCause() + "\n");
            // Android 8 can throw again while disconnecting a failed UiAutomation.
            // Preserve the original assertion or connection error before teardown.
            sendStatus(-2, result);
            finish(Activity.RESULT_CANCELED, result);
        }
    }
}
