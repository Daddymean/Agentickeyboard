package com.ghost.keyboardlab.synthetic;

import android.app.Activity;
import android.os.Bundle;
import android.text.InputType;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;

public final class EditorActivity extends Activity {
    EditText editor;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        editor = new EditText(this);
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        // Fixed prefix avoids sentence auto-capitalization; the tested word is typed
        // through the actual IME, never injected directly into this editor.
        editor.setText("x ");
        editor.setSelection(editor.length());
        setContentView(editor, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        editor.requestFocus();
        editor.postDelayed(() -> getSystemService(InputMethodManager.class)
                .showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT), 300);
    }
}
