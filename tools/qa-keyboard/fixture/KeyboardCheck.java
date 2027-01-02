package com.ghost.keyboardlab.synthetic;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.WindowInsets;
import android.view.MotionEvent;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/** No third-party test framework: real touchscreen events, separate editor-buffer oracle. */
public final class KeyboardCheck extends Instrumentation {
    private final List<String> stages = new ArrayList<>();
    private EditorActivity activity;
    private UiAutomation automation;
    private String stage = "start";
    private String detail = "unknown";

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    private String text() {
        AtomicReference<String> value = new AtomicReference<>();
        runOnMainSync(() -> {
            if (activity.hasWindowFocus() && activity.editor.hasFocus()) {
                value.set(activity.editor.getText().toString());
            }
        });
        return value.get();
    }

    private String awaitText(String expected) {
        final long until = SystemClock.elapsedRealtime() + 5000;
        do {
            String actual = text();
            if (expected.equals(actual)) { detail = "unknown"; return actual; }
            detail = actual == null ? "editor_focus_missing" : "editor_buffer_mismatch";
            SystemClock.sleep(80);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("editor assertion failed");
    }

    private static final class PlatformNode implements KeyTree.Node {
        private final AccessibilityNodeInfo node;
        private final Rect bounds = new Rect();

        PlatformNode(AccessibilityNodeInfo node) {
            this.node = node;
            node.getBoundsInScreen(bounds);
        }

        @Override public boolean visible() { return node.isVisibleToUser(); }
        @Override public boolean enabled() { return node.isEnabled(); }
        @Override public boolean clickable() { return node.isClickable(); }
        @Override public CharSequence pkg() { return node.getPackageName(); }
        @Override public CharSequence cls() { return node.getClassName(); }
        @Override public CharSequence text() { return node.getText(); }
        @Override public CharSequence desc() { return node.getContentDescription(); }
        @Override public int left() { return bounds.left; }
        @Override public int top() { return bounds.top; }
        @Override public int right() { return bounds.right; }
        @Override public int bottom() { return bounds.bottom; }
        @Override public int childCount() { return node.getChildCount(); }
        @Override public KeyTree.Node child(int index) {
            AccessibilityNodeInfo c = node.getChild(index);
            return c == null ? null : new PlatformNode(c);
        }
    }

    private KeyTree.Bounds key(String label) {
        final long until = SystemClock.elapsedRealtime() + 8000;
        do {
            List<KeyTree.Node> roots = new ArrayList<>();
            int imeWindows = 0;
            for (AccessibilityWindowInfo window : automation.getWindows()) {
                if (window.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                    imeWindows++;
                    AccessibilityNodeInfo root = window.getRoot();
                    if (root != null) roots.add(new PlatformNode(root));
                }
            }
            KeyTree.Lookup lookup = KeyTree.find(roots, label,
                    getTargetContext().getResources().getDisplayMetrics().density);
            boolean focused = text() != null;
            if (lookup.hits.size() == 1 && focused) {
                detail = "unknown";
                return lookup.hits.get(0);
            }
            detail = lookup.detail(imeWindows, roots.size(), focused);
            SystemClock.sleep(120);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("unique key unavailable");
    }

    private boolean tapAttempted;

    private int navigationTop(AccessibilityNodeInfo node, int current) {
        if (node == null) return current;
        String id = node.getViewIdResourceName();
        if (node.isVisibleToUser() && ("android:id/input_method_nav_back".equals(id)
                || "android:id/input_method_nav_home".equals(id)
                || "android:id/input_method_nav_ime_switcher".equals(id))) {
            Rect b = new Rect();
            node.getBoundsInScreen(b);
            if (!b.isEmpty()) current = Math.min(current, b.top);
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            current = navigationTop(node.getChild(i), current);
        }
        return current;
    }

    // The pinned IME can extend its bottom row into the system navigation area.
    // Keep the real touch event inside the same Space key, above those controls.
    private KeyTree.Bounds aboveNavigation(KeyTree.Bounds key) {
        int bottomLimit = activity.getWindowManager().getCurrentWindowMetrics().getBounds().bottom;
        final int[] inset = new int[1];
        runOnMainSync(() -> {
            WindowInsets insets = activity.getWindow().getDecorView().getRootWindowInsets();
            if (insets != null) {
                inset[0] = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
            }
        });
        int navTop = bottomLimit - inset[0];
        for (AccessibilityWindowInfo window : automation.getWindows()) {
            if (window.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                navTop = navigationTop(window.getRoot(), navTop);
            }
        }
        if (key.centerY() < navTop) return key;
        if (key.top >= navTop - 1) {
            detail = "space_covered_by_navigation";
            throw new AssertionError("space covered by navigation");
        }
        return new KeyTree.Bounds(key.left, key.top, key.right, navTop);
    }

    private void tap(String label) {
        tapAttempted = false;
        KeyTree.Bounds r = key(label);
        if ("Space".equals(label)) r = aboveNavigation(r);
        tapAttempted = true;
        long time = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN,
                r.centerX(), r.centerY(), 0);
        down.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try {
            if (!automation.injectInputEvent(down, true)) throw new AssertionError("tap down failed");
        } finally { down.recycle(); }
        SystemClock.sleep(45);
        MotionEvent up = MotionEvent.obtain(time, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP,
                r.centerX(), r.centerY(), 0);
        up.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try {
            if (!automation.injectInputEvent(up, true)) throw new AssertionError("tap up failed");
        } finally { up.recycle(); }
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int code = Activity.RESULT_CANCELED;
        try {
            stage = "launch";
            automation = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
            AccessibilityServiceInfo info = automation.getServiceInfo();
            if (info == null) throw new AssertionError("automation service info unavailable");
            info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS | AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
            automation.setServiceInfo(info);
            Intent intent = new Intent(getTargetContext(), EditorActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity = (EditorActivity) startActivitySync(intent);
            stage = "editor_ready";
            awaitText("x ");
            stage = "ime_ready";
            key("e"); // confirm the actual installed IME is visible before typing
            stages.add("editor_ready");
            String prefix = "x ";
            stage = "type";
            for (char ch : "eyboard".toCharArray()) {
                tap(String.valueOf(ch));
                prefix += ch;
                awaitText(prefix);
            }
            stages.add("exact_typing");
            // Real negative control: before Space the corrected output must not exist.
            stage = "before_space";
            if ("x keyboard ".equals(text())) throw new AssertionError("early correction");
            awaitText("x eyboard");
            stages.add("not_corrected_early");
            stage = "space";
            tap("Space");
            awaitText("x keyboard ");
            stages.add("space_autocorrect");
            // Omitted backspace must not qualify as an Undo pass.
            stage = "before_undo";
            if ("x eyboard ".equals(text())) throw new AssertionError("early undo");
            awaitText("x keyboard ");
            stages.add("not_undone_early");
            stage = "undo";
            tap("⌫");
            awaitText("x eyboard ");
            stages.add("backspace_undo");
            code = Activity.RESULT_OK;
            stage = "complete";
        } catch (Throwable e) {
            // Never return user/screen/editor text, stack traces or exception messages.
            result.putString("qa_failure", e.getClass().getSimpleName());
            if ("space".equals(stage) && "editor_focus_missing".equals(detail)) {
                final String[] buffer = new String[1];
                runOnMainSync(() -> buffer[0] = activity.editor.getText().toString());
                if (!tapAttempted) detail = "space_focus_missing_before_tap";
                else if ("x keyboard ".equals(buffer[0])) detail = "space_focus_missing_corrected";
                else if ("x eyboard".equals(buffer[0])) detail = "space_focus_missing_unchanged";
                else detail = "space_focus_missing_after_tap";
            }
            result.putString("qa_detail", detail);
        } finally {
            result.putString("qa_stage", stage);
            result.putString("qa_assertions", String.join(",", stages));
            finish(code, result);
        }
    }
}
