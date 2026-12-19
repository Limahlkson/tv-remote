package com.dave.tvremote;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

/**
 * The settings page: grouped cards with switches, side-by-side choices, a stepper and tap-to-open rows.
 * It stays open while things are changed, and every control re-reads its real value after a press,
 * so it never shows a change that didn't happen. MainActivity says what goes on it.
 */
public class SettingsSheet {

    static final int PAGE = 0xFF000000, CARD = 0xFF1E1E1E, WELL = 0xFF0F0F0F, LINE = 0xFF2E2E2E,
            TEXT = 0xFFF0F0F0, DIM = 0xFF9A9A9A, PICK = 0xFF1E6FC4, BLUE = 0xFF4DA3FF,
            GOOD = 0xFF66BB6A, WARN = 0xFFFFB300, BAD = 0xFFEF5350;

    private final Activity act;
    private final Runnable buzz;
    private final Consumer<SettingsSheet> content;
    private final Dialog dialog;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final LinearLayout list;
    private final TextView note;
    private LinearLayout card;

    public SettingsSheet(Activity act, Runnable buzz, Consumer<SettingsSheet> content, Runnable onClosed) {
        this.act = act;
        this.buzz = buzz;
        this.content = content;

        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(PAGE);

        LinearLayout head = new LinearLayout(act);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(20), dp(12), dp(10), dp(4));
        LinearLayout names = new LinearLayout(act);
        names.setOrientation(LinearLayout.VERTICAL);
        TextView title = text("Settings", 26, TEXT);
        title.setTypeface(null, Typeface.BOLD);
        names.addView(title);
        // fixed height, so a message never moves the page
        note = text("", 13, DIM);
        note.setMaxLines(2);
        note.setEllipsize(TextUtils.TruncateAt.END);
        names.addView(note, new LinearLayout.LayoutParams(-1, dp(38)));
        head.addView(names, new LinearLayout.LayoutParams(0, -2, 1f));
        Widgets.CircleButton close = new Widgets.CircleButton(act, Icons.CLOSE, 0xFF2B2B2B, TEXT).iconScale(0.3f);
        close.setContentDescription("Close settings");
        close.setOnClickListener(v -> close());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(46), dp(46));
        clp.gravity = Gravity.TOP;
        head.addView(close, clp);
        root.addView(head);

        ScrollView scroll = new ScrollView(act);
        scroll.setVerticalScrollBarEnabled(false);
        list = new LinearLayout(act);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(14), 0, dp(14), dp(28));
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        dialog = new Dialog(act, R.style.AppTheme);
        dialog.setContentView(root);
        Window w = dialog.getWindow();
        w.setLayout(-1, -1);
        w.setBackgroundDrawable(new ColorDrawable(PAGE));
        w.setStatusBarColor(PAGE);
        w.setNavigationBarColor(PAGE);
        w.setWindowAnimations(android.R.style.Animation_InputMethod);
        // coming back from a box opened on top (pairing, app picker): show what changed
        ViewTreeObserver.OnWindowFocusChangeListener focus = has -> {
            if (has) rebuild();
        };
        root.getViewTreeObserver().addOnWindowFocusChangeListener(focus);
        dialog.setOnDismissListener(d -> {
            h.removeCallbacksAndMessages(null);
            onClosed.run();
        });
    }

    public void show() {
        clearNote.run();
        rebuild();
        dialog.show();
    }

    public void close() {
        dialog.dismiss();
    }

    /** Builds the rows again from the current settings. The scroll position stays where it was. */
    public void rebuild() {
        list.removeAllViews();
        card = null;
        content.accept(this);
    }

    /** Message under the title for a few seconds; the main screen's status bar is hidden behind this page. */
    public void message(String text, boolean bad) {
        h.removeCallbacks(clearNote);
        note.setText(text);
        note.setTextColor(bad ? BAD : GOOD);
        h.postDelayed(clearNote, bad ? 6000 : 2500);
    }

    private final Runnable clearNote = this::resetNote;

    private void resetNote() {
        note.setText("Changes save straight away");
        note.setTextColor(DIM);
    }

    // ------------------------------------------------------------------ what can go on the page

    public void section(String name) {
        TextView t = text(name, 13, BLUE);
        t.setTypeface(null, Typeface.BOLD);
        t.setPadding(dp(8), dp(20), 0, dp(8));
        if (android.os.Build.VERSION.SDK_INT >= 28) t.setAccessibilityHeading(true);
        list.addView(t);
        startCard();
    }

    /** Big choice on its own at the top, used for which TV. */
    public void bigChoice(String[] options, IntSupplier get, IntConsumer set) {
        list.addView(new Choice(options, get, set, 48, 16), new LinearLayout.LayoutParams(-1, dp(56)));
    }

    /** Tap to open something. The line underneath says how it stands now. */
    public void open(int icon, String title, String state, int stateColour, Runnable onTap) {
        LinearLayout row = row(icon, title, state, stateColour);
        View arrow = new IconView(act, Icons.CHEV_RIGHT, DIM, 0, 0.3f);
        row.addView(arrow, new LinearLayout.LayoutParams(dp(24), dp(24)));
        pressable(row, onTap);
        add(row);
    }

    /** Nothing to press, just how it stands. */
    public void info(int icon, String title, String state, int stateColour) {
        add(row(icon, title, state, stateColour));
    }

    public void toggle(int icon, String title, String about, BooleanSupplier get, Consumer<Boolean> set) {
        LinearLayout row = row(icon, title, about, DIM);
        Switch sw = new Switch(act, get.getAsBoolean());
        row.addView(sw, new LinearLayout.LayoutParams(dp(52), dp(32)));
        row.setContentDescription(title + (get.getAsBoolean() ? ", on" : ", off"));
        pressable(row, () -> {
            set.accept(!get.getAsBoolean());
            boolean on = get.getAsBoolean();
            sw.set(on);
            row.setContentDescription(title + (on ? ", on" : ", off"));
        });
        add(row);
    }

    /** Side-by-side options; the blue one is in use. */
    public void choice(int icon, String title, String about, String[] options, IntSupplier get, IntConsumer set) {
        choice(icon, title, about, options, get, set, null, null);
    }

    /** The same with a small extra button, e.g. Test. */
    public void choice(int icon, String title, String about, String[] options, IntSupplier get, IntConsumer set,
                       String extra, Runnable onExtra) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = row(icon, title, about, DIM);
        if (extra != null) {
            TextView b = text(extra, 13, BLUE);
            b.setTypeface(null, Typeface.BOLD);
            b.setGravity(Gravity.CENTER);
            b.setPadding(dp(14), 0, dp(14), 0);
            b.setBackground(ripple(round(0xFF2B2B2B, 18), 18));
            b.setOnClickListener(v -> {
                buzz.run();
                onExtra.run();
            });
            row.addView(b, new LinearLayout.LayoutParams(-2, dp(36)));
        }
        box.addView(row);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(48));
        lp.setMargins(dp(14), 0, dp(14), dp(14));
        box.addView(new Choice(options, get, set, 40, 14), lp);
        add(box);
    }

    /** Number with minus and plus. */
    public void stepper(int icon, String title, String about, int min, int max, IntSupplier get, IntConsumer set) {
        LinearLayout row = row(icon, title, about, DIM);
        TextView n = text("" + get.getAsInt(), 17, TEXT);
        n.setTypeface(null, Typeface.BOLD);
        n.setGravity(Gravity.CENTER);
        for (int d = -1; d <= 1; d++) {
            if (d == 0) {
                row.addView(n, new LinearLayout.LayoutParams(dp(34), -2));
                continue;
            }
            final int by = d;
            View b = new IconView(act, d < 0 ? Icons.MINUS : Icons.PLUS, TEXT, 0xFF333333, 0.34f);
            b.setContentDescription(title + (d < 0 ? ", less" : ", more"));
            b.setOnClickListener(v -> {
                buzz.run();
                set.accept(Math.max(min, Math.min(max, get.getAsInt() + by)));
                n.setText("" + get.getAsInt());
            });
            row.addView(b, new LinearLayout.LayoutParams(dp(40), dp(40)));
        }
        add(row);
    }

    public void footer(String s) {
        TextView t = text(s, 12, 0xFF6E6E6E);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(22), 0, 0);
        list.addView(t);
    }

    // ------------------------------------------------------------------ building blocks

    private int dp(float v) {
        return Math.round(Widgets.dp(act, v));
    }

    private TextView text(String s, int sp, int colour) {
        TextView t = new TextView(act);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(colour);
        return t;
    }

    private GradientDrawable round(int colour, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(colour);
        g.setCornerRadius(dp(radius));
        return g;
    }

    private RippleDrawable ripple(GradientDrawable back, float radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), back, round(0xFFFFFFFF, radius));
    }

    private void startCard() {
        card = new LinearLayout(act);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(round(CARD, 20));
        card.setClipToOutline(true);
        list.addView(card, new LinearLayout.LayoutParams(-1, -2));
    }

    private void add(View row) {
        if (card.getChildCount() > 0) {
            View line = new View(act);
            line.setBackgroundColor(LINE);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.7f)));
            lp.setMarginStart(dp(64)); // lines up with the words, not the icons
            card.addView(line, lp);
        }
        card.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    private LinearLayout row(int icon, String title, String about, int aboutColour) {
        LinearLayout row = new LinearLayout(act);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(66));
        row.setPadding(dp(14), dp(10), dp(14), dp(10));
        row.addView(new IconView(act, icon, BLUE, 0xFF1B2A3A, 0.46f), new LinearLayout.LayoutParams(dp(36), dp(36)));
        LinearLayout words = new LinearLayout(act);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(dp(14), 0, dp(10), 0);
        words.addView(text(title, 16, TEXT));
        if (about != null) {
            TextView a = text(about, 13, aboutColour);
            a.setPadding(0, dp(1), 0, 0);
            words.addView(a);
        }
        row.addView(words, new LinearLayout.LayoutParams(0, -2, 1f));
        return row;
    }

    private void pressable(View row, Runnable onTap) {
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), null, new ColorDrawable(0xFFFFFFFF)));
        row.setOnClickListener(v -> {
            onTap.run();
            buzz.run(); // after, so turning vibration on can be felt
        });
    }

    /** One of the app's icons, on a round patch if back isn't 0. */
    private static class IconView extends View {
        private final int icon, colour, back;
        private final float scale;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        IconView(Context c, int icon, int colour, int back, float scale) {
            super(c);
            this.icon = icon;
            this.colour = colour;
            this.back = back;
            this.scale = scale;
        }

        @Override
        protected void onDraw(Canvas c) {
            float x = getWidth() / 2f, y = getHeight() / 2f, r = Math.min(x, y);
            if (back != 0) {
                p.setColor(isPressed() ? 0xFF555555 : back);
                c.drawCircle(x, y, r, p);
            }
            Icons.draw(c, icon, x, y, r * scale, colour);
        }

        @Override
        protected void drawableStateChanged() {
            super.drawableStateChanged();
            invalidate();
        }
    }

    /** On/off switch. The whole row takes the press, this just shows it. */
    private static class Switch extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.animation.ArgbEvaluator mix = new android.animation.ArgbEvaluator();
        private float at;
        private ValueAnimator anim;

        Switch(Context c, boolean on) {
            super(c);
            at = on ? 1 : 0;
        }

        void set(boolean on) {
            if (anim != null) anim.cancel();
            anim = ValueAnimator.ofFloat(at, on ? 1 : 0);
            anim.setDuration(160);
            anim.addUpdateListener(a -> {
                at = (float) a.getAnimatedValue();
                invalidate();
            });
            anim.start();
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), ht = getHeight(), r = ht / 2f, gap = ht * 0.13f;
            p.setColor((int) mix.evaluate(at, 0xFF4A4A4A, PICK));
            c.drawRoundRect(0, 0, w, ht, r, r, p);
            p.setColor(0xFFFFFFFF);
            c.drawCircle(r + at * (w - ht), r, r - gap, p);
        }
    }

    private class Choice extends FrameLayout {
        private final TextView[] parts;
        private final String[] options;
        private final IntSupplier get;

        @SuppressLint("ViewConstructor")
        Choice(String[] options, IntSupplier get, IntConsumer set, int height, int sp) {
            super(act);
            this.get = get;
            this.options = options;
            parts = new TextView[options.length];
            LinearLayout bar = new LinearLayout(act);
            bar.setBackground(round(WELL, height / 2f + 4));
            bar.setPadding(dp(4), dp(4), dp(4), dp(4));
            for (int i = 0; i < options.length; i++) {
                final int pick = i;
                TextView t = text(options[i], sp, TEXT);
                t.setGravity(Gravity.CENTER);
                t.setSingleLine(true);
                t.setEllipsize(TextUtils.TruncateAt.END);
                t.setPadding(dp(6), 0, dp(6), 0);
                t.setOnClickListener(v -> {
                    if (get.getAsInt() != pick) set.accept(pick);
                    buzz.run();
                    paint();
                });
                parts[i] = t;
                bar.addView(t, new LinearLayout.LayoutParams(0, -1, 1f));
            }
            addView(bar, new LayoutParams(-1, -1));
            paint();
        }

        void paint() {
            int now = get.getAsInt();
            for (int i = 0; i < parts.length; i++) {
                boolean on = i == now;
                parts[i].setBackground(ripple(round(on ? PICK : 0x00000000, 26), 26));
                parts[i].setTextColor(on ? 0xFFFFFFFF : DIM);
                parts[i].setTypeface(null, on ? Typeface.BOLD : Typeface.NORMAL);
                parts[i].setContentDescription(options[i] + (on ? ", in use" : ""));
            }
        }
    }
}
