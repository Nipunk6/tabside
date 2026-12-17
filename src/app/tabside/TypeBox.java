package app.tabside;

import android.annotation.SuppressLint;
import android.content.Context;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

/** An invisible text field that passes what the on-screen keyboard types straight to the Mac. */
@SuppressLint("ViewConstructor")
final class TypeBox extends View {
    interface Out { void text(String s); void press(String key); boolean hard(KeyEvent e); }

    private final Out out;
    private String composing = "";

    TypeBox(Context c, Out out) {
        super(c);
        this.out = out;
        setFocusable(true);
        setFocusableInTouchMode(true);
    }

    @Override public boolean onCheckIsTextEditor() { return true; }

    /** Keyboards rewrite a word while it is being typed or swiped: send only the difference. */
    private void replace(String was, String now) {
        int same = 0;
        while (same < was.length() && same < now.length() && was.charAt(same) == now.charAt(same)) same++;
        for (int i = was.codePointCount(same, was.length()); i > 0; i--) out.press("Backspace");
        String[] lines = now.substring(same).split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) out.press("Enter");
            if (!lines[i].isEmpty()) out.text(lines[i]);
        }
    }

    @Override public InputConnection onCreateInputConnection(EditorInfo info) {
        composing = "";
        info.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD;
        info.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_ACTION_NONE;
        return new BaseInputConnection(this, false) {
            @Override public boolean commitText(CharSequence s, int at) { replace(composing, s.toString()); composing = ""; return true; }
            @Override public boolean setComposingText(CharSequence s, int at) { replace(composing, s.toString()); composing = s.toString(); return true; }
            @Override public boolean finishComposingText() { composing = ""; return true; }
            @Override public boolean deleteSurroundingText(int before, int after) {
                for (int i = 0; i < before; i++) out.press("Backspace");
                for (int i = 0; i < after; i++) out.press("Delete");
                return true;
            }
            @Override public boolean sendKeyEvent(KeyEvent e) { return out.hard(e); }
            @Override public boolean performEditorAction(int a) { out.press("Enter"); return true; }
        };
    }
}
