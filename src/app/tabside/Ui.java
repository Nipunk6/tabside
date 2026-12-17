package app.tabside;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Colours and small building blocks shared by the app's screens. */
final class Ui {
    static final int BG = 0xFF12151B, PANEL = 0xFF1D222B, LINE = 0xFF343C49, TEXT = 0xFFEEF1F5, SOFT = 0xFFA3ADBB, GO = 0xFFFFB454, ON_GO = 0xFF241500,
        BUTTON = 0xFF2B323E, CHOSEN = 0xFF3A4352;
    static final int FILL = ViewGroup.LayoutParams.MATCH_PARENT, WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    private final Context c;
    final float dp;

    Ui(Context c) { this.c = c; dp = c.getResources().getDisplayMetrics().density; }

    int px(float v) { return Math.round(v * dp); }

    GradientDrawable box(int colour, float radius, int line) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(colour);
        d.setCornerRadius(radius * dp);
        if (line != 0) d.setStroke(Math.max(1, px(1)), line);
        return d;
    }

    TextView text(String s, float size, int colour) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(colour);
        return t;
    }

    TextView button(String s, float size, Runnable click) {
        TextView t = text(s, size, TEXT);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);         // before the height: it resets that
        t.setMinHeight(px(48));
        t.setPadding(px(10), 0, px(10), 0);
        t.setClickable(true);
        t.setFocusable(true);
        if (click != null) t.setOnClickListener(v -> click.run());
        paint(t, BUTTON, TEXT);
        return t;
    }

    void paint(TextView t, int colour, int text) {
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), box(colour, 10, 0), box(0xFFFFFFFF, 10, 0)));
        t.setTextColor(text);
    }

    TextView strong(String s, Runnable click) {
        TextView t = button(s, 16, click);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(px(28), 0, px(28), 0);
        paint(t, GO, ON_GO);
        return t;
    }

    /** A square-ish button with a picture above its name. */
    View tile(int icon, String name, boolean on, Runnable click) {
        LinearLayout l = stack(true);
        l.setGravity(Gravity.CENTER);
        ImageView i = new ImageView(c);
        i.setImageDrawable(c.getDrawable(icon).mutate());
        i.setColorFilter(on ? ON_GO : TEXT);
        l.addView(i, at(px(24), px(24), 0, 0, 0));
        TextView t = text(name, 12.5f, on ? ON_GO : TEXT);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        l.addView(t, at(FILL, WRAP, 0, 0, 6));
        l.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), box(on ? GO : BUTTON, 12, 0), box(0xFFFFFFFF, 12, 0)));
        l.setContentDescription(name);
        l.setOnClickListener(v -> click.run());
        return l;
    }

    LinearLayout stack(boolean down) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(down ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        return l;
    }

    LinearLayout.LayoutParams at(int w, int h, float weight, float left, float top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h, weight);
        p.setMargins(px(left), px(top), 0, 0);
        return p;
    }

    interface Pick { void pick(String value); }

    /** A row of choices with one picked. Names and values alternate. */
    View choices(String now, Pick pick, String... pairs) {
        LinearLayout row = stack(false);
        row.setBackground(box(BG, 12, 0));
        row.setPadding(px(4), px(4), px(4), px(4));
        for (int i = 0; i < pairs.length; i += 2) {
            String value = pairs[i + 1];
            TextView b = button(pairs[i], 15, () -> pick.pick(value));
            boolean on = value.equals(now);
            b.setMinHeight(px(44));
            b.setPadding(px(2), 0, px(2), 0);
            b.setSelected(on);
            paint(b, on ? CHOSEN : BG, TEXT);
            row.addView(b, at(0, WRAP, 1, i == 0 ? 0 : 4, 0));
        }
        return row;
    }
}
