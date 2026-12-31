package com.ghost.keyboardlab.synthetic;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/** No third-party test framework: real touchscreen events, separate editor-buffer oracle. */
public final class KeyboardCheck extends Instrumentation {
    private static final String KEYBOARD = "com.aistudio.agentickeyboard.vqkymt";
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

    private void collect(AccessibilityNodeInfo node, String label, List<Rect> hits) {
        if (node == null) return;
        CharSequence pkg = node.getPackageName(), value = node.getText();
        if (node.isVisibleToUser() && node.isEnabled() && node.isClickable()
                && KEYBOARD.contentEquals(pkg == null ? "" : pkg)
                && label.contentEquals(value == null ? "" : value)) {
            Rect bounds = new Rect();
            node.getBoundsInScreen(bounds);
            if (!bounds.isEmpty() && bounds.left >= 0 && bounds.top >= 0
                    && bounds.right <= 4096 && bounds.bottom <= 4096) {
                hits.add(bounds);
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            collect(node.getChild(i), label, hits);
        }
    }

    private Rect key(String label) {
        final long until = SystemClock.elapsedRealtime() + 8000;
        do {
            List<Rect> hits = new ArrayList<>();
            int imeWindows = 0, roots = 0;
            for (AccessibilityWindowInfo window : automation.getWindows()) {
                if (window.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                    imeWindows++;
                    AccessibilityNodeInfo root = window.getRoot();
                    if (root != null) roots++;
                    collect(root, label, hits);
                }
            }
            if (hits.size() == 1 && text() != null) { detail = "unknown"; return hits.get(0); }
            detail = imeWindows == 0 ? "ime_window_missing" : roots == 0 ? "ime_root_missing"
                    : hits.isEmpty() ? "key_not_accessible" : hits.size() > 1 ? "key_ambiguous"
                    : "editor_focus_missing";
            SystemClock.sleep(120);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("unique key unavailable");
    }

    private void tap(String label) {
        Rect r = key(label);
        long time = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN,
                r.exactCenterX(), r.exactCenterY(), 0);
        down.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try {
            if (!automation.injectInputEvent(down, true)) throw new AssertionError("tap down failed");
        } finally { down.recycle(); }
        SystemClock.sleep(45);
        MotionEvent up = MotionEvent.obtain(time, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP,
                r.exactCenterX(), r.exactCenterY(), 0);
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
            info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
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
            result.putString("qa_detail", detail);
        } finally {
            result.putString("qa_stage", stage);
            result.putString("qa_assertions", String.join(",", stages));
            finish(code, result);
        }
    }
}
