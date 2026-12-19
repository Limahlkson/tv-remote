package com.dave.tvremote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class MainActivity extends Activity {

    static final int PAGE = 0xFF000000, CARD = 0xFF2B2B2B, BTN = 0xFF3A3A3A, PAD = 0xFF1B1B1B,
            BLUE = 0xFF4DA3FF, ORANGE = 0xFFFF5500, RED = 0xFFD32F2F, TEXT = 0xFFE8E8E8,
            DIM = 0xFF9A9A9A, AMBER = 0xFFFFB300, TV_PAD = 0xFF2A2210, GREEN = 0xFF2E7D32;

    static final String[] DIRS = {"dpad_up", "dpad_down", "dpad_left", "dpad_right"};
    static final int[] IR_DIRS = {IrRemote.UP, IrRemote.DOWN, IrRemote.LEFT, IrRemote.RIGHT};

    // Known UK apps: package, label, tile colour, text colour
    static final String[][] FAVOURITES = {
            {"uk.co.bbc.iplayer", "BBC iPlayer", "#FFB0127A", "#FFFFFFFF"},
            {"com.netflix.ninja", "NETFLIX", "#FFFFFFFF", "#FFE50914"},
            {"com.amazon.firetv.youtube", "YouTube", "#FFFFFFFF", "#FFFF0000"},
            {"com.channel4.ondemand", "Channel 4", "#FFA8E08C", "#FF000000"},
            {"air.ITVMobilePlayer", "ITVX", "#FF1E1E5A", "#FFDDFF55"},
            {"com.amazon.cloud9", "Prime Video", "#FF1A98FF", "#FFFFFFFF"},
            {"com.disney.disneyplus", "Disney+", "#FF0E2D78", "#FFFFFFFF"},
            {"com.mobileiq.demand5", "My5", "#FF111111", "#FFFFFFFF"},
            {"com.bskyb.nowtv.beta", "NOW", "#FF00818A", "#FFFFFFFF"},
    };

    SharedPreferences prefs;
    FireTvClient ftv;
    IrRemote ir;
    Vibrator vibrator;
    final Handler h = new Handler(Looper.getMainLooper());

    TextView title, statusBar, doneBtn;
    View statusDot, titleRowView;
    FrameLayout padArea;
    Widgets.TouchPad trackpad;
    Widgets.Dpad dpad;
    Widgets.CircleButton backBtn, moonBtn, commentsBtn, momWayBtn;
    LinearLayout tabContent;
    TextView[] tabViews = new TextView[3];
    int currentTab = 1;
    boolean tvMode;
    long lastToast;
    List<FireTvClient.App> apps;
    final Map<String, Bitmap> iconCache = new HashMap<>();
    final Runnable leaveTvMode = () -> setTvMode(false);

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("tvremote", MODE_PRIVATE);
        vibrator = getSystemService(Vibrator.class);
        ir = new IrRemote(this);
        momTv = prefs.getInt("tv", 0) == 1;
        gtv = new GoogleTvClient(new GoogleTvClient.Store() {
            @Override
            public String get(String key) {
                return prefs.getString(key, null);
            }

            @Override
            public void put(String key, String value) {
                prefs.edit().putString(key, value).apply();
            }
        }, h::post);
        gtv.configure(prefs.getString("momIp", null), prefs.getBoolean("momLinked", false));
        gtv.setListener(this::onMomTvState);
        ftv = new FireTvClient();
        ftv.configure(prefs.getString("ip", null), prefs.getString("token", null), prefs.getString("mac", null));
        ftv.setListener(this::onFireTvStatus);
        yt = new YouTubeAccount(prefs);
        adb = new AdbClient(prefs);
        voice = new VoiceEngine();
        voice.prepare(this, 2); // bump when the bundled model changes

        getWindow().setStatusBarColor(PAGE);
        getWindow().setNavigationBarColor(CARD);
        setContentView(buildUi());
        applyControlStyle();
        applyTv();

        if (!momTv && !ftv.isPaired()) h.postDelayed(this::showDevicePicker, 600);
        handleShare(getIntent());
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (momTv) {
            gtv.warmUp();
            return;
        }
        ftv.warmUp();
        if (ftv.isPaired() && apps == null) loadApps();
    }

    @Override
    protected void onStop() {
        super.onStop();
        gtv.disconnect(); // opened again as soon as the app is back or a button needs it
    }

    @Override
    protected void onPause() {
        super.onPause();
        scanSafety.run(); // let go of rewind / fast forward if the app is left mid-hold
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (prefs.getBoolean("volKeys", true)
                && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            irPress(keyCode == KeyEvent.KEYCODE_VOLUME_UP ? IrRemote.VOL_UP : IrRemote.VOL_DOWN, false);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (prefs.getBoolean("volKeys", true)
                && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    // ------------------------------------------------------------------ UI

    int dp(float v) {
        return Math.round(Widgets.dp(this, v));
    }

    View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(PAGE);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(CARD);
        float rr = dp(28);
        cardBg.setCornerRadii(new float[]{rr, rr, rr, rr, 0, 0, 0, 0});
        card.setBackground(cardBg);
        card.setPadding(dp(14), dp(4), dp(14), dp(10));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(-1, 0, 1f);
        cardLp.topMargin = dp(10);
        root.addView(card, cardLp);

        // grab handle
        View handle = new View(this);
        GradientDrawable hb = new GradientDrawable();
        hb.setColor(0xFF4A4A4A);
        hb.setCornerRadius(dp(3));
        handle.setBackground(hb);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(56), dp(5));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = dp(2);
        card.addView(handle, hlp);

        // header: sleep | name | menu
        FrameLayout header = new FrameLayout(this);
        Widgets.CircleButton moon = new Widgets.CircleButton(this, Icons.MOON, 0, TEXT).iconScale(0.5f)
                .action(() -> ftvAction("sleep"), false);
        moonBtn = moon;
        header.addView(moon, new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.START | Gravity.CENTER_VERTICAL));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setGravity(Gravity.CENTER);
        statusDot = new View(this);
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(DIM);
        statusDot.setBackground(dot);
        titleRow.addView(statusDot, new LinearLayout.LayoutParams(dp(9), dp(9)));
        title = new TextView(this);
        title.setTextColor(BLUE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setPadding(dp(8), 0, 0, 0);
        titleRow.addView(title);
        titleRow.setOnClickListener(v -> showTvList());
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(-2, dp(48), Gravity.CENTER);
        tlp.leftMargin = dp(56);
        tlp.rightMargin = dp(56);
        header.addView(titleRow, tlp);
        titleRowView = titleRow;

        // Status bar: sits over the Fire TV name so nothing below it moves when it shows
        statusBar = new TextView(this);
        statusBar.setTextColor(0xFFFFFFFF);
        statusBar.setGravity(Gravity.CENTER);
        statusBar.setMaxLines(2);
        statusBar.setEllipsize(TextUtils.TruncateAt.END);
        statusBar.setPadding(dp(10), 0, dp(10), 0);
        statusBar.setAutoSizeTextTypeUniformWithConfiguration(10, 15, 1, TypedValue.COMPLEX_UNIT_SP);
        GradientDrawable sbg = new GradientDrawable();
        sbg.setColor(GREEN);
        sbg.setCornerRadius(dp(12));
        statusBar.setBackground(sbg);
        statusBar.setVisibility(View.GONE);
        statusBar.setOnClickListener(v -> statusTapped());
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(-1, dp(38), Gravity.CENTER);
        slp.leftMargin = dp(46);
        slp.rightMargin = dp(46);
        header.addView(statusBar, slp);

        // Done button for tile edit mode, also over the name
        doneBtn = new TextView(this);
        doneBtn.setText("Done");
        doneBtn.setTextColor(0xFFFFFFFF);
        doneBtn.setTypeface(null, Typeface.BOLD);
        doneBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        doneBtn.setGravity(Gravity.CENTER);
        GradientDrawable dbg = new GradientDrawable();
        dbg.setColor(BLUE);
        dbg.setCornerRadius(dp(19));
        doneBtn.setBackground(dbg);
        doneBtn.setVisibility(View.GONE);
        doneBtn.setOnClickListener(v -> stopEditMode(true));
        header.addView(doneBtn, new FrameLayout.LayoutParams(dp(120), dp(38), Gravity.CENTER));

        Widgets.CircleButton more = new Widgets.CircleButton(this, Icons.MORE, 0, TEXT).iconScale(0.5f)
                .action(this::showSettings, false);
        header.addView(more, new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.END | Gravity.CENTER_VERTICAL));
        card.addView(header, new LinearLayout.LayoutParams(-1, dp(42)));

        // Media / Apps / Channels drawer
        LinearLayout drawer = new LinearLayout(this);
        drawer.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable db = new GradientDrawable();
        db.setColor(0xFF353535);
        db.setCornerRadius(dp(26));
        drawer.setBackground(db);
        LinearLayout tabs = new LinearLayout(this);
        String[] names = {"Media", "Apps", "Channels"};
        for (int i = 0; i < 3; i++) {
            TextView t = new TextView(this);
            t.setText(names[i]);
            t.setGravity(Gravity.CENTER);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            final int idx = i;
            t.setOnClickListener(v -> selectTab(idx));
            tabViews[i] = t;
            tabs.addView(t, new LinearLayout.LayoutParams(0, dp(36), 1f));
        }
        drawer.addView(tabs);
        tabViews[2].setOnClickListener(null);
        tabViews[2].setOnTouchListener(channelsHold);
        tabContent = new LinearLayout(this);
        tabContent.setGravity(Gravity.CENTER_VERTICAL);
        tabContent.setPadding(dp(6), dp(2), dp(6), dp(6));
        drawer.addView(tabContent, new LinearLayout.LayoutParams(-1, dp(58)));
        LinearLayout.LayoutParams drLp = new LinearLayout.LayoutParams(-1, -2);
        drLp.topMargin = dp(2);
        drLp.bottomMargin = dp(4);
        card.addView(drawer, drLp);
        selectTab(prefs.getInt("tab", 1));

        // pad area with notched corner buttons
        padArea = new FrameLayout(this);
        trackpad = new Widgets.TouchPad(this, PAD, padListener);
        dpad = new Widgets.Dpad(this, padListener);
        padArea.addView(trackpad, new FrameLayout.LayoutParams(-1, -1));
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER);
        dlp.setMargins(dp(40), dp(30), dp(40), dp(30));
        padArea.addView(dpad, dlp);

        int corner = dp(74), ring = dp(9);
        int notch = dp(64), notchRing = dp(7);          // keyboard + mute: 50dp button inside the notch
        int side = dp(50);                              // mic + comments match that 50dp
        Widgets.CircleButton kb = new Widgets.CircleButton(this, Icons.KEYBOARD, BTN, TEXT).ring(CARD, notchRing)
                .iconScale(0.42f).action(this::showKeyboard, false);
        padArea.addView(kb, cornerLp(notch, Gravity.TOP | Gravity.START));
        Widgets.CircleButton mute = new Widgets.CircleButton(this, Icons.MUTE, BTN, TEXT).ring(CARD, notchRing)
                .iconScale(0.38f).action(() -> irPress(IrRemote.MUTE, false), false);
        padArea.addView(mute, cornerLp(notch, Gravity.TOP | Gravity.END));
        int columnEnd = (notch / 2 - dp(10)) - side / 2;  // centre the column under the mute button
        Widgets.CircleButton mic = new Widgets.CircleButton(this, Icons.MIC, 0xFFCC0000, 0xFFFFFFFF)
                .iconScale(0.36f).action(this::micDown, false).release(this::micUp);
        micBtn = mic;
        FrameLayout.LayoutParams micLp = new FrameLayout.LayoutParams(side, side, Gravity.TOP | Gravity.END);
        micLp.topMargin = notch - dp(10) + dp(8);
        micLp.setMarginEnd(columnEnd);
        padArea.addView(mic, micLp);
        Widgets.CircleButton comments = new Widgets.CircleButton(this, Icons.COMMENTS, BTN, TEXT)
                .iconScale(0.36f).action(this::openComments, false);
        commentsBtn = comments;
        FrameLayout.LayoutParams comLp = new FrameLayout.LayoutParams(side, side, Gravity.TOP | Gravity.END);
        comLp.topMargin = micLp.topMargin + side + dp(10);
        comLp.setMarginEnd(columnEnd);
        padArea.addView(comments, comLp);
        // Mom's TV: infrared / Wi-Fi switch, in the place Comments has on My TV
        momWayBtn = new Widgets.CircleButton(this, Icons.NONE, BTN, 0xFFFFFFFF).text("IR")
                .action(this::switchMomWay, false);
        padArea.addView(momWayBtn, new FrameLayout.LayoutParams(comLp));
        Widgets.CircleButton home = new Widgets.CircleButton(this, Icons.HOME, ORANGE, 0xFFFFFFFF).ring(CARD, ring)
                .iconScale(0.36f).action(this::homePressed, false);
        padArea.addView(home, cornerLp(corner + dp(6), Gravity.BOTTOM | Gravity.END));

        // Rewind, play/pause and fast forward in an arc around Home
        float homeSize = 74 + 6, homeCentre = homeSize / 2f - 10; // dp from the pad's bottom-right corner
        float small = 46, arc = homeSize / 2f + small / 2f + 8;
        int[] mediaIcons = {Icons.REWIND, Icons.PLAY_PAUSE, Icons.FFWD};
        Runnable[] mediaDown = {
                () -> scanPress(false, true),
                this::playPausePressed,
                () -> scanPress(true, true)
        };
        Runnable[] mediaUp = {() -> scanPress(false, false), null, () -> scanPress(true, false)};
        double[] angles = {180, 225, 270}; // left of Home, diagonal, above Home
        for (int i = 0; i < 3; i++) {
            double a = Math.toRadians(angles[i]);
            float fromRight = homeCentre - (float) (arc * Math.cos(a));
            float fromBottom = homeCentre - (float) (arc * Math.sin(a));
            Widgets.CircleButton mb = new Widgets.CircleButton(this, mediaIcons[i], BTN, TEXT)
                    .iconScale(0.3f).action(mediaDown[i], false).release(mediaUp[i]);
            FrameLayout.LayoutParams mlp = new FrameLayout.LayoutParams(dp(small), dp(small),
                    Gravity.BOTTOM | Gravity.END);
            mlp.setMarginEnd(dp(fromRight - small / 2f));
            mlp.bottomMargin = dp(fromBottom - small / 2f);
            padArea.addView(mb, mlp);
        }

        // Back sits on the right, straight above fast forward
        float backSize = 52;
        float ffFromBottom = homeCentre + arc;              // fast forward is directly above Home
        float backFromBottom = ffFromBottom + small / 2f + 10 + backSize / 2f;
        backBtn = new Widgets.CircleButton(this, Icons.BACK, BTN, TEXT).iconScale(0.36f)
                .action(this::backPressed, false);
        FrameLayout.LayoutParams backLp = new FrameLayout.LayoutParams(dp(backSize), dp(backSize),
                Gravity.BOTTOM | Gravity.END);
        backLp.setMarginEnd(dp(homeCentre - backSize / 2f));
        backLp.bottomMargin = dp(backFromBottom - backSize / 2f);
        padArea.addView(backBtn, backLp);
        LinearLayout.LayoutParams padLp = new LinearLayout.LayoutParams(-1, 0, 1f);
        padLp.topMargin = dp(14);
        card.addView(padArea, padLp);
        if (prefs.getBoolean("mirrored", false)) mirrorPadButtons();

        // TV volume and channel rockers (infrared)
        LinearLayout rockers = new LinearLayout(this);
        rockers.setGravity(Gravity.CENTER);
        Widgets.Rocker vol = new Widgets.Rocker(this, Icons.MINUS, Icons.PLUS, "VOL", BTN,
                right -> irPress(right ? IrRemote.VOL_UP : IrRemote.VOL_DOWN, true));
        Widgets.Rocker ch = new Widgets.Rocker(this, Icons.CHEV_DOWN, Icons.CHEV_UP, "CH", BTN,
                right -> irPress(right ? IrRemote.CH_UP : IrRemote.CH_DOWN, true));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, -1, 1f);
        rlp.setMargins(dp(4), 0, dp(4), 0);
        rockers.addView(ch, rlp);
        // swap the pad's buttons between the left and right sides
        Widgets.CircleButton swap = new Widgets.CircleButton(this, Icons.SWAP, BTN, TEXT).iconScale(0.42f)
                .action(this::toggleMirror, false);
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(dp(44), dp(44));
        swLp.setMargins(dp(2), 0, dp(2), 0);
        rockers.addView(swap, swLp);
        LinearLayout.LayoutParams rlp2 = new LinearLayout.LayoutParams(0, -1, 1f);
        rlp2.setMargins(dp(4), 0, dp(4), 0);
        rockers.addView(vol, rlp2);
        LinearLayout.LayoutParams rocLp = new LinearLayout.LayoutParams(-1, dp(58));
        rocLp.topMargin = dp(10);
        card.addView(rockers, rocLp);

        // bottom row: Fire TV menu | Fire TV settings | TV input | TV power
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER);
        top.addView(labelled(new Widgets.CircleButton(this, Icons.MENU, BTN, TEXT)
                .action(this::menuPressed, false), "Menu"), weight());
        top.addView(labelled(new Widgets.CircleButton(this, Icons.GEAR, BTN, TEXT)
                .action(this::openFireTvSettings, false), "Settings"), weight());
        top.addView(labelled(new Widgets.CircleButton(this, Icons.INPUT, BTN, TEXT)
                .action(this::inputPressed, false), "Input / AV"), weight());
        top.addView(labelled(new Widgets.CircleButton(this, Icons.POWER, RED, 0xFFFFFFFF).iconScale(0.34f)
                .action(() -> irPress(IrRemote.POWER, false), false), "TV power"), weight());
        LinearLayout.LayoutParams topLp = new LinearLayout.LayoutParams(-1, dp(84));
        topLp.topMargin = dp(10);
        card.addView(top, topLp);

        return root;
    }

    LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, -1, 1f);
    }

    View labelled(View button, String label) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(56), dp(56));
        col.addView(button, lp);
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(DIM);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        t.setGravity(Gravity.CENTER);
        col.addView(t, new LinearLayout.LayoutParams(-2, -2));
        return col;
    }

    /** Swap button: everything on the right of the pad goes to the left, and the other way round. */
    void toggleMirror() {
        buzz();
        boolean now = !prefs.getBoolean("mirrored", false);
        prefs.edit().putBoolean("mirrored", now).apply();
        mirrorPadButtons();
    }

    /** Flips each pad button's side and side margins. Doing it twice puts everything back. */
    void mirrorPadButtons() {
        for (int i = 0; i < padArea.getChildCount(); i++) {
            View v = padArea.getChildAt(i);
            if (v == trackpad || v == dpad) continue;
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) v.getLayoutParams();
            int g = lp.gravity;
            int hor = g & Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK;
            int vert = g & ~Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK;
            if (hor == Gravity.START) hor = Gravity.END;
            else if (hor == Gravity.END) hor = Gravity.START;
            else if (hor == Gravity.LEFT) hor = Gravity.RIGHT;
            else if (hor == Gravity.RIGHT) hor = Gravity.LEFT;
            lp.gravity = vert | hor;
            int s = lp.getMarginStart(), e = lp.getMarginEnd();
            lp.setMarginStart(e);
            lp.setMarginEnd(s);
            v.setLayoutParams(lp);
        }
        padArea.requestLayout();
    }

    FrameLayout.LayoutParams cornerLp(int size, int gravity) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size, gravity);
        int off = -dp(10);
        if ((gravity & Gravity.TOP) == Gravity.TOP) lp.topMargin = off;
        if ((gravity & Gravity.BOTTOM) == Gravity.BOTTOM) lp.bottomMargin = off;
        if ((gravity & Gravity.START) == Gravity.START) lp.setMarginStart(off);
        if ((gravity & Gravity.END) == Gravity.END) lp.setMarginEnd(off);
        return lp;
    }

    void applyControlStyle() {
        boolean useDpad = prefs.getBoolean("dpadMode", false);
        trackpad.setVisibility(useDpad ? View.GONE : View.VISIBLE);
        dpad.setVisibility(useDpad ? View.VISIBLE : View.GONE);
        padArea.setClipChildren(false);
        ((ViewGroup) padArea.getParent()).setClipChildren(false);
    }

    // ------------------------------------------------------------------ tabs

    void selectTab(int i) {
        stopEditMode(false);
        currentTab = i;
        prefs.edit().putInt("tab", i).apply();
        for (int k = 0; k < 3; k++) {
            TextView t = tabViews[k];
            t.setTextColor(k == i ? 0xFFFFFFFF : DIM);
            t.setTypeface(null, k == i ? Typeface.BOLD : Typeface.NORMAL);
            if (k == i) {
                GradientDrawable g = new GradientDrawable();
                g.setColor(0xFF4A4A4A);
                g.setCornerRadius(dp(22));
                t.setBackground(g);
            } else {
                t.setBackground(null);
            }
        }
        tabContent.removeAllViews();
        tileLooks.clear();
        if (i == 0) {
            tabContent.addView(new PillButton(this, Icons.REWIND, () -> scanPress(false, true),
                    () -> scanPress(false, false)), pillLp());
            tabContent.addView(pill(Icons.PLAY_PAUSE, this::playPausePressed), pillLp());
            tabContent.addView(new PillButton(this, Icons.FFWD, () -> scanPress(true, true),
                    () -> scanPress(true, false)), pillLp());
        } else if (i == 1) {
            buildAppsRow();
        } else {
            buildChannelsRow();
        }
    }

    View pill(int icon, Runnable r) {
        return new PillButton(this, icon, r, null);
    }

    LinearLayout.LayoutParams pillLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1f);
        lp.setMargins(dp(5), 0, dp(5), 0);
        return lp;
    }

    /** Rounded rectangle button used in the drawer. */
    class PillButton extends View {
        final int icon;
        final Runnable r, up;
        final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

        PillButton(Context c, int icon, Runnable r, Runnable up) {
            super(c);
            this.icon = icon;
            this.r = r;
            this.up = up;
        }

        @Override
        protected void onDraw(android.graphics.Canvas c) {
            p.setColor(isPressed() ? 0xFF3A3A3A : 0xFF262626);
            float rad = getHeight() / 2.4f;
            c.drawRoundRect(new android.graphics.RectF(0, 0, getWidth(), getHeight()), rad, rad, p);
            Icons.draw(c, icon, getWidth() / 2f, getHeight() / 2f, getHeight() * 0.2f, 0xFFFFFFFF);
        }

        @Override
        public boolean onTouchEvent(android.view.MotionEvent e) {
            int a = e.getActionMasked();
            if (a == android.view.MotionEvent.ACTION_DOWN) {
                setPressed(true);
                invalidate();
                r.run();
            } else if (a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL) {
                if (up != null && isPressed()) up.run();
                setPressed(false);
                invalidate();
                if (a == android.view.MotionEvent.ACTION_UP) performClick();
            }
            return true;
        }

        @Override
        public boolean performClick() {
            return super.performClick();
        }
    }

    void buildAppsRow() {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        hs.addView(row);
        tabContent.addView(hs, new LinearLayout.LayoutParams(-1, -1));

        List<String[]> tiles = new ArrayList<>();
        Map<String, String> iconUrls = new HashMap<>();
        final String orderKey = momTv ? "order_apps_mom" : "order_apps";
        if (momTv) {
            for (String[] a : MOM_APPS) tiles.add(a);
        } else if (apps != null && !apps.isEmpty()) {
            Map<String, FireTvClient.App> byId = new HashMap<>();
            for (FireTvClient.App a : apps) byId.put(a.id, a);
            for (FireTvClient.App a : apps) {
                if (FireTvClient.isSmartTube(a)) {
                    byId.remove(a.id);
                    tiles.add(new String[]{a.id, "SmartTube", "#FFCC0000", "#FFFFFFFF"});
                    if (a.icon != null && !a.icon.isEmpty()) iconUrls.put(a.id, a.icon);
                }
            }
            for (String[] f : FAVOURITES) {
                FireTvClient.App a = byId.remove(f[0]);
                if (a != null) {
                    tiles.add(f);
                    if (a.icon != null && !a.icon.isEmpty()) iconUrls.put(a.id, a.icon);
                }
            }
            List<FireTvClient.App> rest = new ArrayList<>(byId.values());
            rest.sort((x, y) -> x.name.compareToIgnoreCase(y.name));
            for (FireTvClient.App a : rest) {
                tiles.add(new String[]{a.id, a.name, "#FF444444", "#FFFFFFFF"});
                if (a.icon != null && !a.icon.isEmpty()) iconUrls.put(a.id, a.icon);
            }
        } else {
            for (String[] f : FAVOURITES) tiles.add(f);
        }
        applySavedOrder(tiles, t -> t[0], orderKey);

        for (String[] t : tiles) {
            FrameLayout tile = new FrameLayout(this);
            GradientDrawable g = new GradientDrawable();
            g.setColor(android.graphics.Color.parseColor(t[2]));
            g.setCornerRadius(dp(18));
            tile.setBackground(g);
            tile.setClipToOutline(true);
            tile.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(18));
                }
            });
            TextView tv = new TextView(this);
            tv.setText(t[1]);
            tv.setTextColor(android.graphics.Color.parseColor(t[3]));
            tv.setTypeface(null, Typeface.BOLD);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, t[1].length() > 11 ? 11 : 14);
            tv.setGravity(Gravity.CENTER);
            tv.setMaxLines(2);
            tv.setPadding(dp(6), 0, dp(6), 0);
            tile.addView(tv, new FrameLayout.LayoutParams(-1, -1));
            String url = iconUrls.get(t[0]);
            ImageView iv = null;
            if (url != null) {
                iv = new ImageView(this);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                tile.addView(iv, new FrameLayout.LayoutParams(-1, -1));
                Bitmap cached = iconCache.get(url);
                if (cached != null) {
                    iv.setImageBitmap(cached);
                } else {
                    final ImageView into = iv;
                    ftv.loadBitmap(url, (bmp, err) -> {
                        iconCache.put(url, bmp);
                        into.setImageBitmap(bmp);
                    });
                }
            }
            final String pkg = t[0];
            registerTile(tile, pkg, t[1], orderKey, android.graphics.Color.parseColor(t[2]),
                    android.graphics.Color.parseColor(t[3]), tv, iv);
            setupTile(tile, pkg, () -> {
                if (momTv) {
                    openMomApp(t);
                    return;
                }
                buzz();
                ftvCall(() -> ftv.launchApp(pkg));
            }, hs, orderKey);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(104), dp(48));
            lp.setMargins(dp(5), 0, dp(5), 0);
            row.addView(tile, lp);
        }
    }

    // ---- hold a tile to rearrange the Apps / Channels rows ---------------------------------

    boolean editMode;
    LinearLayout editRow;
    HorizontalScrollView editScroll;
    String editKey;
    final Map<View, android.animation.ObjectAnimator> wiggles = new HashMap<>();
    final java.util.Random rnd = new java.util.Random();

    /** Saved order first (by id), anything new keeps its default place after those. */
    <T> void applySavedOrder(List<T> items, java.util.function.Function<T, String> id, String prefKey) {
        List<String> saved = new ArrayList<>();
        try {
            org.json.JSONArray arr = new org.json.JSONArray(prefs.getString(prefKey, "[]"));
            for (int i = 0; i < arr.length(); i++) saved.add(arr.getString(i));
        } catch (Exception ignored) {
        }
        if (saved.isEmpty()) return;
        items.sort((a, b) -> {
            int ia = saved.indexOf(id.apply(a)), ib = saved.indexOf(id.apply(b));
            if (ia < 0) ia = Integer.MAX_VALUE;
            if (ib < 0) ib = Integer.MAX_VALUE;
            return Integer.compare(ia, ib);
        });
    }

    // drag state: the picked-up tile follows the finger, the others slide out of its way,
    // and the row's real order only changes once the finger lifts
    View dragView;
    final List<View> dragTiles = new ArrayList<>();
    int dragFrom, dragTo;
    float dragSlot, dragStartRawX, dragLastRawX, dragScrolled;
    boolean dragMoved;
    float touchRawX;
    String lastTapId;
    long lastTapAt;

    /** Tap = open. Hold = wiggle mode and pick it up. In wiggle mode: drag to move, double tap for colour. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    void setupTile(View tile, String id, Runnable onTap, HorizontalScrollView hs, String prefKey) {
        tile.setTag(id);
        tile.setOnClickListener(v -> {
            if (!editMode) onTap.run();
        });
        tile.setOnLongClickListener(v -> {
            if (editMode) return true;
            v.getParent().requestDisallowInterceptTouchEvent(true); // stop the row scrolling under the drag
            startEditMode((LinearLayout) v.getParent(), hs, prefKey);
            beginDrag(v, touchRawX);
            dragMoved = true; // letting go after the hold isn't a tap
            return true;
        });
        tile.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            touchRawX = e.getRawX();
            if (!editMode) return false;
            switch (a) {
                case android.view.MotionEvent.ACTION_DOWN:
                    if (dragView != null) return false; // one tile at a time
                    v.getParent().requestDisallowInterceptTouchEvent(true);
                    beginDrag(v, e.getRawX());
                    return true;
                case android.view.MotionEvent.ACTION_MOVE:
                    if (dragView == v) moveDrag(e.getRawX());
                    return true;
                case android.view.MotionEvent.ACTION_UP:
                    v.setPressed(false);
                    if (dragView == v) {
                        boolean tap = !dragMoved;
                        endDrag();
                        if (tap) tileTapped(v);
                    }
                    return true;
                case android.view.MotionEvent.ACTION_CANCEL:
                    v.setPressed(false);
                    if (dragView == v) endDrag();
                    return true;
                default:
                    return true;
            }
        });
    }

    void startEditMode(LinearLayout row, HorizontalScrollView hs, String prefKey) {
        editMode = true;
        editRow = row;
        editScroll = hs;
        editKey = prefKey;
        row.setClipChildren(false);
        hs.setClipChildren(false);
        buzz();
        for (int i = 0; i < row.getChildCount(); i++) {
            View v = row.getChildAt(i);
            if (v.getTag() != null) startWiggle(v);
        }
        if (statusKind == ST_NONE) clearStatus(); // shows Done in place of the name
        toast("Drag to move. Double tap to change colour. Done is at the top.");
    }

    void startWiggle(View v) {
        android.animation.ObjectAnimator a = android.animation.ObjectAnimator.ofFloat(v, "rotation", -1.8f, 1.8f);
        a.setDuration(120 + rnd.nextInt(40));
        a.setRepeatMode(android.animation.ValueAnimator.REVERSE);
        a.setRepeatCount(android.animation.ValueAnimator.INFINITE);
        a.setStartDelay(rnd.nextInt(90));
        a.start();
        wiggles.put(v, a);
    }

    void stopWiggle(View v) {
        android.animation.ObjectAnimator a = wiggles.remove(v);
        if (a != null) a.cancel();
        v.setRotation(0);
    }

    void stopEditMode(boolean save) {
        if (!editMode) return;
        if (dragView != null) endDrag();
        editMode = false;
        for (android.animation.ObjectAnimator a : wiggles.values()) a.cancel();
        wiggles.clear();
        if (editRow != null) {
            for (int i = 0; i < editRow.getChildCount(); i++) {
                View v = editRow.getChildAt(i);
                v.setRotation(0);
                v.setTranslationX(0);
                v.setScaleX(1);
                v.setScaleY(1);
                v.setTranslationZ(0);
            }
            if (save) saveRowOrder();
        }
        lastTapId = null;
        if (statusKind == ST_NONE) clearStatus(); // name back in place of Done
    }

    void saveRowOrder() {
        if (editRow == null || editKey == null) return;
        org.json.JSONArray arr = new org.json.JSONArray();
        for (int i = 0; i < editRow.getChildCount(); i++) {
            Object tag = editRow.getChildAt(i).getTag();
            if (tag != null) arr.put(String.valueOf(tag));
        }
        prefs.edit().putString(editKey, arr.toString()).apply();
    }

    void beginDrag(View v, float rawX) {
        LinearLayout row = (LinearLayout) v.getParent();
        if (row == null) return;
        dragTiles.clear();
        for (int i = 0; i < row.getChildCount(); i++) {
            View c = row.getChildAt(i);
            if (c.getTag() != null) dragTiles.add(c);
        }
        dragView = v;
        dragFrom = dragTo = dragTiles.indexOf(v);
        dragSlot = dragTiles.size() > 1 ? dragTiles.get(1).getLeft() - dragTiles.get(0).getLeft() : v.getWidth();
        if (dragSlot <= 0) dragSlot = v.getWidth() + dp(10);
        dragStartRawX = dragLastRawX = rawX;
        dragScrolled = 0;
        dragMoved = false;
        stopWiggle(v);
        v.setTranslationZ(dp(10)); // draw over its neighbours
        v.animate().scaleX(1.07f).scaleY(1.07f).setDuration(120).start();
        h.removeCallbacks(dragAutoScroll);
        h.post(dragAutoScroll);
    }

    void moveDrag(float rawX) {
        if (dragView == null) return;
        dragLastRawX = rawX;
        if (Math.abs(rawX - dragStartRawX) > dp(6)) dragMoved = true;
        float dx = rawX - dragStartRawX + dragScrolled;
        int n = dragTiles.size();
        // don't let it go past the first or last place
        float minDx = -dragFrom * dragSlot, maxDx = (n - 1 - dragFrom) * dragSlot;
        dx = Math.max(minDx - dragSlot * 0.3f, Math.min(maxDx + dragSlot * 0.3f, dx));
        dragView.setTranslationX(dx);
        int to = Math.round(dragFrom + dx / dragSlot);
        to = Math.max(0, Math.min(n - 1, to));
        if (to != dragTo) {
            dragTo = to;
            buzz();
            for (int i = 0; i < n; i++) {
                View t = dragTiles.get(i);
                if (t == dragView) continue;
                float shift = 0;
                if (dragFrom < dragTo && i > dragFrom && i <= dragTo) shift = -dragSlot;
                else if (dragTo < dragFrom && i >= dragTo && i < dragFrom) shift = dragSlot;
                t.animate().translationX(shift).setDuration(140).start();
            }
        }
    }

    /** Near either edge of the row, scroll it along so the tile can go further. */
    final Runnable dragAutoScroll = new Runnable() {
        @Override
        public void run() {
            if (dragView == null || editScroll == null) return;
            int[] loc = new int[2];
            editScroll.getLocationOnScreen(loc);
            float x = dragLastRawX - loc[0];
            int step = 0;
            if (x < dp(48)) step = -dp(9);
            else if (x > editScroll.getWidth() - dp(48)) step = dp(9);
            if (step != 0) {
                int before = editScroll.getScrollX();
                editScroll.scrollBy(step, 0);
                int moved = editScroll.getScrollX() - before;
                if (moved != 0) {
                    dragScrolled += moved;
                    moveDrag(dragLastRawX);
                }
            }
            h.postDelayed(this, 16);
        }
    };

    /** Finger up: put the tile in its new place for real, then save. */
    void endDrag() {
        h.removeCallbacks(dragAutoScroll);
        View v = dragView;
        dragView = null;
        if (v == null) return;
        final int from = dragFrom, to = dragTo;
        final List<View> tiles = new ArrayList<>(dragTiles);
        // after this touch event has finished, never while it's still being delivered
        h.post(() -> {
            LinearLayout row = (LinearLayout) v.getParent();
            if (row != null && from != to && to >= 0 && to < tiles.size()) {
                int toIndex = row.indexOfChild(tiles.get(to));
                row.removeView(v);
                row.addView(v, toIndex);
            }
            for (View t : tiles) {
                t.animate().cancel();
                t.setTranslationX(0);
            }
            v.animate().cancel();
            v.setScaleX(1);
            v.setScaleY(1);
            v.setTranslationZ(0);
            if (editMode) {
                startWiggle(v);
                saveRowOrder();
            }
        });
    }

    /** Two taps on the same tile in wiggle mode: pick its colour. */
    void tileTapped(View v) {
        String id = String.valueOf(v.getTag());
        long now = System.currentTimeMillis();
        if (id.equals(lastTapId) && now - lastTapAt < 450) {
            lastTapId = null;
            showColourPicker(v);
        } else {
            lastTapId = id;
            lastTapAt = now;
        }
    }

    // ---- tile colours (double tap a tile in wiggle mode) -----------------------------------

    /** What a tile looks like by default, so "Default" can put it back. */
    static class TileLook {
        String name, prefKey;
        int bg, fg;
        TextView label;
        View image; // app banner; hidden while a custom colour is set so the colour shows
    }

    final Map<View, TileLook> tileLooks = new HashMap<>();

    static final int[] TILE_COLOURS = {
            0xFFD32F2F, 0xFFE91E63, 0xFF8E24AA, 0xFF5E35B1, 0xFF3949AB,
            0xFF1E88E5, 0xFF039BE5, 0xFF00ACC1, 0xFF00897B, 0xFF43A047,
            0xFF7CB342, 0xFFC0CA33, 0xFFFDD835, 0xFFFFB300, 0xFFFB8C00,
            0xFFF4511E, 0xFF6D4C41, 0xFF546E7A, 0xFF111111, 0xFFFFFFFF,
    };

    org.json.JSONObject tileColours(String prefKey) {
        try {
            return new org.json.JSONObject(prefs.getString("colours_" + prefKey, "{}"));
        } catch (Exception e) {
            return new org.json.JSONObject();
        }
    }

    static int contrastText(int c) {
        int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
        return (0.299 * r + 0.587 * g + 0.114 * b) > 160 ? 0xFF000000 : 0xFFFFFFFF;
    }

    void registerTile(View tile, String id, String name, String prefKey, int bg, int fg, TextView label, View image) {
        TileLook look = new TileLook();
        look.name = name;
        look.prefKey = prefKey;
        look.bg = bg;
        look.fg = fg;
        look.label = label;
        look.image = image;
        tileLooks.put(tile, look);
        org.json.JSONObject saved = tileColours(prefKey);
        if (saved.has(id)) paintTile(tile, saved.optInt(id));
    }

    /** colour 0 = back to the tile's own look. */
    void paintTile(View tile, int colour) {
        TileLook look = tileLooks.get(tile);
        if (look == null) return;
        int bg = colour == 0 ? look.bg : colour;
        ((GradientDrawable) tile.getBackground()).setColor(bg);
        look.label.setTextColor(colour == 0 ? look.fg : contrastText(colour));
        if (look.image != null) look.image.setVisibility(colour == 0 ? View.VISIBLE : View.GONE);
    }

    void showColourPicker(View tile) {
        TileLook look = tileLooks.get(tile);
        if (look == null) return;
        buzz();
        String id = String.valueOf(tile.getTag());
        org.json.JSONObject saved = tileColours(look.prefKey);
        int current = saved.optInt(id, 0);
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(dp(16), dp(12), dp(16), dp(4));
        AlertDialog[] dlg = new AlertDialog[1];
        java.util.function.IntConsumer choose = colour -> {
            org.json.JSONObject all = tileColours(look.prefKey);
            try {
                if (colour == 0) all.remove(id);
                else all.put(id, colour);
            } catch (Exception ignored) {
            }
            prefs.edit().putString("colours_" + look.prefKey, all.toString()).apply();
            paintTile(tile, colour);
            if (dlg[0] != null) dlg[0].dismiss();
        };
        int perRow = 5;
        LinearLayout row = null;
        for (int i = 0; i < TILE_COLOURS.length; i++) {
            if (i % perRow == 0) {
                row = new LinearLayout(this);
                row.setGravity(Gravity.CENTER);
                grid.addView(row, new LinearLayout.LayoutParams(-1, dp(56)));
            }
            final int col = TILE_COLOURS[i];
            View sw = new View(this);
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(col);
            if (col == current) g.setStroke(dp(4), BLUE);
            else g.setStroke(dp(1), 0xFF666666);
            sw.setBackground(g);
            sw.setOnClickListener(v -> choose.accept(col));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(44), dp(44));
            lp.setMargins(dp(5), 0, dp(5), 0);
            row.addView(sw, lp);
        }
        dlg[0] = new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("Colour for " + look.name)
                .setView(grid)
                .setNeutralButton("Default", (d, w) -> choose.accept(0))
                .setNegativeButton("Cancel", null)
                .show();
    }

    @Override
    public void onBackPressed() {
        if (editMode) {
            stopEditMode(true);
            return;
        }
        super.onBackPressed();
    }

    void loadApps() {
        ftv.loadApps((list, err) -> {
            if (list != null && !list.isEmpty()) {
                apps = list;
                if (currentTab == 1 && !momTv) selectTab(1);
            }
        });
    }

    // ------------------------------------------------------------------ actions

    final Widgets.PadListener padListener = new Widgets.PadListener() {
        @Override
        public void onDirection(int dir, boolean isRepeat) {
            if (tvMode) {
                if (isRepeat && ir.busy()) return;
                irPress(IR_DIRS[dir], false);
                bumpTvMode();
                return;
            }
            if (momTv) {
                irPress(IR_DIRS[dir], isRepeat);
                return;
            }
            if (isRepeat && ftv.busy()) return; // skip rather than pile up
            buzz();
            ftvAction(DIRS[dir], false);
        }

        @Override
        public void onSelect() {
            if (tvMode) {
                irPress(IrRemote.OK, false);
                bumpTvMode();
                return;
            }
            if (momTv) {
                irPress(IrRemote.OK, false);
                return;
            }
            buzz();
            if (checkPaired()) ftv.keyed("select");
        }
    };

    boolean scanHeld;
    boolean scanHeldForward;
    final Runnable scanSafety = () -> {
        if (this.momScan != 0) momScanPress(false, false);
        if (scanHeld) {
            scanHeld = false;
            ftv.scanKey(scanHeldForward, false);
        }
    };

    /** Rewind / fast forward behave like the physical remote: tap to skip, hold to scrub. */
    void scanPress(boolean forward, boolean down) {
        if (momTv || momScan != 0) {
            momScanPress(forward, down);
            return;
        }
        if (down) {
            if (!checkPaired()) return;
            buzz();
            scanHeld = true;
            scanHeldForward = forward;
            ftv.scanKey(forward, true);
            h.removeCallbacks(scanSafety);
            h.postDelayed(scanSafety, 15000); // never leave the TV scrubbing
        } else if (scanHeld) {
            scanHeld = false;
            h.removeCallbacks(scanSafety);
            ftv.scanKey(forward, false);
        }
    }

    // ---- hold-to-talk voice search (offline, inside the app) --------------------------------

    static final int REQ_MIC = 43, REQ_IMPORT = 44;
    VoiceEngine voice;
    Widgets.CircleButton micBtn;
    boolean micHeld;
    String lastHeard;

    int appVersion() {
        try {
            return (int) getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode();
        } catch (Exception e) {
            return 1;
        }
    }

    static final long TAP_MS = 450;           // shorter than this = tap (open search), longer = speech
    long micDownAt;
    boolean recording;
    final Runnable showListening = () -> {
        if (micHeld && recording) {
            buzz();
            showVoiceBanner("Listening…   let go to type it on the TV");
            micBtn.setFill(0xFF2E7D32);
        }
    };

    /** Mic down: start recording at once so the first word isn't lost; a quick tap throws it away. */
    void micDown() {
        buzz();
        micDownAt = System.currentTimeMillis();
        micHeld = true;
        lastHeard = null;
        recording = false;
        if (!(momTv ? gtv.isLinked() : ftv.isPaired())) return;
        boolean haveMic = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
        if (haveMic && voice.state() == VoiceEngine.READY && !voice.isRecording()) {
            recording = voice.start(new VoiceEngine.Listener() {
                @Override
                public void onPartial(String text) {
                    lastHeard = text;
                    if (System.currentTimeMillis() - micDownAt >= TAP_MS) {
                        showVoiceBanner("“" + text + "”" + (micHeld ? "   let go to type it" : "   typing…"));
                    }
                }

                @Override
                public void onFinal(String text) {
                    recording = false;
                    endVoiceUi();
                    String q = text != null && !text.isEmpty() ? text : (lastHeard == null ? "" : lastHeard);
                    if (q.isEmpty()) {
                        toast("Didn't catch that. Hold the mic, speak, then let go.");
                    } else {
                        sendSpokenSearch(q);
                    }
                }

                @Override
                public void onError(String message) {
                    recording = false;
                    endVoiceUi();
                    toast(message);
                }
            });
        }
        h.postDelayed(showListening, TAP_MS);
    }

    /** Mic up: a tap opens the search box; after a hold, the words are typed into it. */
    void micUp() {
        micHeld = false;
        h.removeCallbacks(showListening);
        long held = System.currentTimeMillis() - micDownAt;
        if (held < TAP_MS) {
            if (recording) voice.cancel();
            recording = false;
            endVoiceUi();
            tapOpenSearch();
            return;
        }
        if (!checkPaired()) return;
        if (recording) {
            showVoiceBanner(lastHeard != null ? "“" + lastHeard + "”   typing…" : "Working it out…");
            voice.stop();
            return;
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, REQ_MIC);
        } else {
            toast("Voice: " + voiceStatus());
        }
    }

    boolean searchUsesSmartTube() {
        return prefs.getBoolean("useSmartTube", true);
    }

    /** Tap: put the TV on the search box, ready for speech. */
    void tapOpenSearch() {
        if (!checkPaired()) return;
        if (momTv) {
            askYouTubeTyped();
            return;
        }
        if (adbReady() && searchUsesSmartTube()) {
            // SmartTube opens Search with the cursor in the box, from any screen
            openOnTv("https://www.youtube.com/tv?launch=voice", "Opening search…");
            return;
        }
        String app = searchUsesSmartTube() ? "SmartTube" : "YouTube";
        toast("Opening " + app + " search…");
        ftv.openSearch(searchUsesSmartTube(), smartTubePackage(), (ok, err) -> {
            if (err != null) {
                searchError(err);
            } else {
                toast("Search box ready. Hold the mic and speak.");
            }
        });
    }

    /** Spoken words: type them into the search box that's already open, then Select to search. */
    void sendSpokenSearch(String q) {
        if (momTv || (adbReady() && searchUsesSmartTube())) {
            openOnTv(resultsUrl(q), "Searching:  “" + q + "”");
            return;
        }
        showVoiceBanner("Typing on TV:  “" + q + "”");
        ftv.typeSearch(q, false, searchUsesSmartTube(), smartTubePackage(), (ok, err) -> {
            h.postDelayed(this::endVoiceUi, 2500);
            if (err != null) searchError(err);
        });
    }

    void searchError(String err) {
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle(searchUsesSmartTube() ? "SmartTube search" : "YouTube search")
                .setMessage(err)
                .setPositiveButton("OK", null)
                .setNeutralButton("Pick SmartTube", (d, w) -> pickSmartTubeApp())
                .show();
    }

    // ---- status bar over the Fire TV name ----------------------------------------------------

    static final int ST_NONE = 0, ST_INFO = 1, ST_FAILED = 2, ST_TVMODE = 3, ST_FLASH = 4;
    int statusKind = ST_NONE;
    final Runnable clearFailed = () -> {
        if (statusKind == ST_FAILED || statusKind == ST_FLASH) clearStatus();
    };

    void showStatus(String text, int color, int kind) {
        h.removeCallbacks(clearFailed);
        statusKind = kind;
        statusBar.setText(text);
        ((GradientDrawable) statusBar.getBackground()).setColor(color);
        statusBar.setTextColor(kind == ST_TVMODE ? 0xFF000000 : 0xFFFFFFFF);
        statusBar.setVisibility(View.VISIBLE);
        titleRowView.setVisibility(View.INVISIBLE);
        doneBtn.setVisibility(View.GONE);
    }

    /** Back to the Fire TV name (or the TV-menu bar / Done button if one of those is still wanted). */
    void clearStatus() {
        h.removeCallbacks(clearFailed);
        if (tvMode) {
            showStatus("TV menu mode. Tap here when done", AMBER, ST_TVMODE);
            return;
        }
        statusKind = ST_NONE;
        statusBar.setVisibility(View.GONE);
        if (editMode) {
            doneBtn.setVisibility(View.VISIBLE);
            titleRowView.setVisibility(View.INVISIBLE);
        } else {
            doneBtn.setVisibility(View.GONE);
            titleRowView.setVisibility(View.VISIBLE);
        }
    }

    void statusTapped() {
        if (statusKind == ST_TVMODE) setTvMode(false);
        else if (statusKind == ST_FAILED || statusKind == ST_FLASH) clearStatus();
    }

    /** Short green message in the status bar that goes by itself. */
    void flash(String text) {
        showStatus(text, GREEN, ST_FLASH);
        h.postDelayed(clearFailed, 2500);
    }

    void showVoiceBanner(String text) {
        showStatus(text, GREEN, ST_INFO);
    }

    void endVoiceUi() {
        if (statusKind == ST_INFO) clearStatus();
        micBtn.setFill(0xFFCC0000);
    }

    String voiceStatus() {
        switch (voice.state()) {
            case VoiceEngine.READY:
                return "ready (offline, built in)";
            case VoiceEngine.LOADING:
                return "getting ready…";
            default:
                return "failed: " + voice.failReason();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_MIC) {
            if (grantResults.length > 0 && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                toast("Mic ready. Hold the mic button, speak, then let go.");
            } else {
                toast("Voice search needs the microphone");
            }
        }
    }

    @Override
    protected void onDestroy() {
        if (voice != null) voice.stop();
        super.onDestroy();
    }

    void askYouTubeTyped() {
        EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setHint("What do you want to watch?");
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(et, new LinearLayout.LayoutParams(-1, -2));
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("Search YouTube")
                .setView(box)
                .setPositiveButton("Search", (d, w) -> {
                    String q = et.getText().toString().trim();
                    if (!q.isEmpty()) runYouTubeSearch(q);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ---- SmartTube ---------------------------------------------------------------------

    /** SmartTube as the Fire TV's app list reports it, if it's there. */
    FireTvClient.App detectedSmartTube() {
        if (apps == null) return null;
        for (FireTvClient.App a : apps) if (FireTvClient.isSmartTube(a)) return a;
        return null;
    }

    /** Package to use: the one picked in settings, else the detected one, else let the client guess. */
    String smartTubePackage() {
        String chosen = prefs.getString("smartTubeChosen", null);
        if (chosen != null) return chosen;
        FireTvClient.App a = detectedSmartTube();
        return a == null ? null : a.id;
    }

    String smartTubeLabel() {
        String chosen = prefs.getString("smartTubeChosen", null);
        if (chosen != null) return prefs.getString("smartTubeChosenName", chosen) + " (picked)";
        FireTvClient.App a = detectedSmartTube();
        if (a != null) return a.name + " (found)";
        return apps == null ? "checking…" : "not found, tap to pick";
    }

    void pickSmartTubeApp() {
        if (!checkPaired()) return;
        if (apps == null || apps.isEmpty()) {
            toast("Getting the Fire TV's app list…");
            ftv.loadApps((list, err) -> {
                if (list != null && !list.isEmpty()) {
                    apps = list;
                    pickSmartTubeApp();
                } else {
                    toast("Couldn't get the app list from the Fire TV");
                }
            });
            return;
        }
        List<FireTvClient.App> sorted = new ArrayList<>(apps);
        sorted.sort((x, y) -> {
            boolean a = FireTvClient.isSmartTube(x), b = FireTvClient.isSmartTube(y);
            if (a != b) return a ? -1 : 1;
            return x.name.compareToIgnoreCase(y.name);
        });
        String[] names = new String[sorted.size()];
        for (int i = 0; i < names.length; i++) {
            FireTvClient.App a = sorted.get(i);
            names[i] = (FireTvClient.isSmartTube(a) ? "▶ " : "") + a.name + "\n" + a.id;
        }
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("Which app is SmartTube?")
                .setItems(names, (d, w) -> {
                    FireTvClient.App a = sorted.get(w);
                    prefs.edit().putString("smartTubeChosen", a.id).putString("smartTubeChosenName", a.name).apply();
                    toast("Voice search will use " + a.name);
                })
                .setNeutralButton("Auto-detect", (d, w) -> {
                    prefs.edit().remove("smartTubeChosen").remove("smartTubeChosenName").apply();
                    toast("SmartTube: " + smartTubeLabel());
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** Typed search or a channel tile: open the search box, type, search. */
    static String resultsUrl(String q) {
        try {
            return "https://www.youtube.com/results?search_query=" + java.net.URLEncoder.encode(q, "UTF-8");
        } catch (Exception e) {
            return "https://www.youtube.com/results?search_query=" + q.replace(' ', '+');
        }
    }

    void runYouTubeSearch(String q) {
        if (!checkPaired()) return;
        if (momTv || (adbReady() && searchUsesSmartTube())) {
            openOnTv(resultsUrl(q), "Searching:  “" + q + "”");
            return;
        }
        toast("Searching " + (searchUsesSmartTube() ? "SmartTube" : "YouTube") + " for \"" + q + "\"…");
        ftv.typeSearch(q, true, searchUsesSmartTube(), smartTubePackage(), (ok, err) -> {
            if (err != null) searchError(err);
        });
    }

    // ---- YouTube channel favourites (Channels tab) --------------------------------------

    YouTubeAccount yt;

    static class Channel {
        String id = "", title = "", handle = "";

        String key() {
            if (!id.isEmpty()) return id;
            if (!handle.isEmpty()) return handle.toLowerCase();
            return "name:" + title.toLowerCase();
        }

        String avatarKey() {
            return !id.isEmpty() ? id : handle;
        }

        String pageUrl() {
            if (!id.isEmpty()) return "https://www.youtube.com/channel/" + id;
            if (!handle.isEmpty()) return "https://www.youtube.com/" + handle;
            return null;
        }
    }

    static final long CHANNEL_HOLD_MS = 5000;
    boolean channelsHoldFired;
    long channelsHoldStart;
    final Runnable channelsCountdown = new Runnable() {
        @Override
        public void run() {
            long held = System.currentTimeMillis() - channelsHoldStart;
            if (held >= CHANNEL_HOLD_MS) {
                channelsHoldFired = true;
                tabViews[2].setText("Channels");
                buzz();
                showChannelManager();
                return;
            }
            long left = (CHANNEL_HOLD_MS - held + 999) / 1000;
            tabViews[2].setText("Hold " + left + "…");
            h.postDelayed(this, 250);
        }
    };

    /** Tap Channels = show favourites. Hold 5 s = choose favourites. */
    final View.OnTouchListener channelsHold = (v, e) -> {
        switch (e.getActionMasked()) {
            case android.view.MotionEvent.ACTION_DOWN:
                channelsHoldFired = false;
                channelsHoldStart = System.currentTimeMillis();
                h.postDelayed(channelsCountdown, 600);
                return true;
            case android.view.MotionEvent.ACTION_UP:
                h.removeCallbacks(channelsCountdown);
                tabViews[2].setText("Channels");
                if (!channelsHoldFired) selectTab(2);
                v.performClick();
                return true;
            case android.view.MotionEvent.ACTION_CANCEL:
                h.removeCallbacks(channelsCountdown);
                tabViews[2].setText("Channels");
                return true;
            default:
                return true;
        }
    };

    List<Channel> loadChannels() {
        List<Channel> out = new ArrayList<>();
        try {
            org.json.JSONArray arr = new org.json.JSONArray(prefs.getString("subs", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.getJSONObject(i);
                Channel c = new Channel();
                c.id = o.optString("id", "");
                c.title = o.optString("title", "");
                c.handle = o.optString("handle", "");
                if (!c.title.isEmpty()) out.add(c);
            }
        } catch (Exception ignored) {
        }
        out.sort((a, b) -> a.title.compareToIgnoreCase(b.title));
        return out;
    }

    void saveChannels(List<Channel> list) {
        org.json.JSONArray arr = new org.json.JSONArray();
        for (Channel c : list) {
            try {
                arr.put(new org.json.JSONObject().put("id", c.id).put("title", c.title).put("handle", c.handle));
            } catch (Exception ignored) {
            }
        }
        prefs.edit().putString("subs", arr.toString()).apply();
    }

    java.util.Set<String> loadFavKeys() {
        java.util.Set<String> out = new java.util.HashSet<>();
        try {
            org.json.JSONArray arr = new org.json.JSONArray(prefs.getString("favChannels", "[]"));
            for (int i = 0; i < arr.length(); i++) out.add(arr.getString(i));
        } catch (Exception ignored) {
        }
        return out;
    }

    void saveFavKeys(java.util.Set<String> keys) {
        prefs.edit().putString("favChannels", new org.json.JSONArray(keys).toString()).apply();
    }

    List<Channel> favouriteChannels() {
        java.util.Set<String> fav = loadFavKeys();
        List<Channel> out = new ArrayList<>();
        for (Channel c : loadChannels()) if (fav.contains(c.key())) out.add(c);
        return out;
    }

    void buildChannelsRow() {
        List<Channel> favs = favouriteChannels();
        if (favs.isEmpty()) {
            TextView hint = new TextView(this);
            hint.setText("Hold the Channels tab for 5 seconds to pick your favourite YouTube channels");
            hint.setTextColor(DIM);
            hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            hint.setGravity(Gravity.CENTER);
            hint.setPadding(dp(12), 0, dp(12), 0);
            hint.setOnClickListener(v -> showChannelManager());
            tabContent.addView(hint, new LinearLayout.LayoutParams(-1, -1));
            return;
        }
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        hs.addView(row);
        tabContent.addView(hs, new LinearLayout.LayoutParams(-1, -1));
        int[] palette = {0xFF8E24AA, 0xFF1E88E5, 0xFF00897B, 0xFFF4511E, 0xFF6D4C41, 0xFF3949AB, 0xFFC0CA33, 0xFFD81B60};
        applySavedOrder(favs, Channel::key, "order_channels");
        for (Channel c : favs) {
            FrameLayout tile = new FrameLayout(this);
            GradientDrawable g = new GradientDrawable();
            g.setColor(palette[Math.abs(c.title.hashCode()) % palette.length]);
            g.setCornerRadius(dp(18));
            tile.setBackground(g);
            tile.setClipToOutline(true);
            tile.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(18));
                }
            });
            LinearLayout inner = new LinearLayout(this);
            inner.setGravity(Gravity.CENTER_VERTICAL);
            inner.setPadding(dp(6), 0, dp(8), 0);
            ImageView avatar = new ImageView(this);
            avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
            avatar.setClipToOutline(true);
            avatar.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setOval(0, 0, view.getWidth(), view.getHeight());
                }
            });
            avatar.setVisibility(View.GONE);
            inner.addView(avatar, new LinearLayout.LayoutParams(dp(32), dp(32)));
            TextView tv = new TextView(this);
            tv.setText(c.title);
            tv.setTextColor(0xFFFFFFFF);
            tv.setTypeface(null, Typeface.BOLD);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, c.title.length() > 14 ? 11 : 13);
            tv.setMaxLines(2);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setPadding(dp(6), 0, 0, 0);
            inner.addView(tv, new LinearLayout.LayoutParams(-1, -2));
            tile.addView(inner, new FrameLayout.LayoutParams(-1, -1));
            loadAvatar(c, avatar);
            registerTile(tile, c.key(), c.title, "order_channels",
                    palette[Math.abs(c.title.hashCode()) % palette.length], 0xFFFFFFFF, tv, null);
            setupTile(tile, c.key(), () -> {
                buzz();
                openChannel(c);
            }, hs, "order_channels");
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(136), dp(48));
            lp.setMargins(dp(5), 0, dp(5), 0);
            row.addView(tile, lp);
        }
    }

    /** Channel tile: open that channel's page in SmartTube. No fallback: it opens or it says failed. */
    void openChannel(Channel c) {
        if (!checkPaired()) return;
        String url = c.pageUrl();
        if (url != null) {
            openOnTv(url, "Opening " + c.title + "…");
            return;
        }
        // added by name only: look the channel up once, remember it, then open it
        showVoiceBanner("Finding " + c.title + "…");
        avatarExec.execute(() -> {
            String id = lookupChannelId(c.title);
            h.post(() -> {
                endVoiceUi();
                if (id == null) {
                    failed("couldn't find a channel called " + c.title);
                    return;
                }
                List<Channel> all = loadChannels();
                java.util.Set<String> fav = loadFavKeys();
                String oldKey = c.key();
                for (Channel x : all) if (x.key().equals(oldKey)) x.id = id;
                c.id = id;
                if (fav.remove(oldKey)) fav.add(c.key());
                saveChannels(all);
                saveFavKeys(fav);
                openOnTv(c.pageUrl(), "Opening " + c.title + "…");
            });
        });
    }

    /** Public YouTube search, channels only; first channel ID on the page. */
    static String lookupChannelId(String name) {
        try {
            String html = webGet("https://www.youtube.com/results?search_query="
                    + java.net.URLEncoder.encode(name, "UTF-8") + "&sp=EgIQAg%253D%253D", 1_500_000);
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"channelId\":\"(UC[\\w-]{22})\"").matcher(html);
            return m.find() ? m.group(1) : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Errors show in red where the Fire TV name is, for a few seconds (tap to clear). */
    void failed(String why) {
        micBtn.setFill(0xFFCC0000);
        showStatus("Failed: " + why, RED, ST_FAILED);
        h.postDelayed(clearFailed, 5000);
        if (liveStatus != null) liveStatus.setText("Failed: " + why); // keyboard box covers the bar
    }

    // ---- ADB: hand the Fire TV a link (channel page, search results) ---------------------

    AdbClient adb;

    boolean adbReady() {
        return prefs.getBoolean("adbOk", false) && ftv.getIp() != null;
    }

    static String shellQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    /** Opens a YouTube link in SmartTube on the TV through ADB. Says "Failed" if it can't. */
    void openOnTv(String url, String status) {
        if (url == null) {
            failed("no link for that channel");
            return;
        }
        if (momTv) {
            openOnMomTv(url, status);
            return;
        }
        showVoiceBanner(status);
        String pkg = smartTubePackage();
        String find = pkg != null ? "p=" + shellQuote(pkg) + "; "
                : "p=$(pm list packages | grep -i -E 'smarttube|videomanager' | head -n 1 | cut -d: -f2); ";
        // SmartTube re-runs its start-up steps for every link, which can pop up its account picker.
        // Watch for that picker for a few seconds and close it with Back: the current account stays selected.
        String cmd = find + "am start -a android.intent.action.VIEW -d " + shellQuote(url) + " -p \"$p\"; "
                + "for i in 1 2 3 4 5 6 7 8 9 10; do sleep 0.5; "
                + "if dumpsys window | grep -E 'mCurrentFocus|mFocusedWindow' | grep -q AppDialogActivity; "
                + "then input keyevent 4; break; fi; done";
        adb.shell(ftv.getIp(), cmd, () -> showVoiceBanner("On the TV: tick Always allow, then OK (use the trackpad)"),
                (out, err) -> {
                    if (err != null) {
                        failed(err);
                        return;
                    }
                    if (out == null || out.contains("Error") || out.contains("Exception")) {
                        failed("SmartTube couldn't open it");
                        return;
                    }
                    prefs.edit().putBoolean("adbOk", true).apply();
                    h.postDelayed(this::endVoiceUi, 1500);
                });
    }

    void showAdbSetup() {
        if (!checkPaired()) return;
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("Fire TV developer connection")
                .setMessage("One-off, on the TV:\n\n"
                        + "1. Settings > My Fire TV > About. Select your Fire TV's name and press OK 7 times "
                        + "until it says you're a developer.\n"
                        + "2. Back, then My Fire TV > Developer options > turn ADB debugging ON.\n"
                        + "3. Tap Connect. The TV asks \"Allow USB debugging?\": tick Always allow and press OK "
                        + "(the trackpad here works for that).\n\n"
                        + "Then channel tiles open the channel itself, and voice search goes straight to results.")
                .setPositiveButton("Connect", (d, w) -> testAdb())
                .setNeutralButton(prefs.getBoolean("adbOk", false) ? "Turn off" : "Later", (d, w) -> {
                    if (prefs.getBoolean("adbOk", false)) {
                        prefs.edit().putBoolean("adbOk", false).apply();
                        toast("Direct links off");
                    }
                })
                .show();
    }

    void testAdb() {
        showVoiceBanner("Connecting to the Fire TV…");
        adb.shell(ftv.getIp(), "echo tvremote-ok",
                () -> showVoiceBanner("On the TV: tick Always allow, then OK (use the trackpad)"),
                (out, err) -> {
                    endVoiceUi();
                    if (out != null && out.contains("tvremote-ok")) {
                        prefs.edit().putBoolean("adbOk", true).apply();
                        toast("Connected. Channel tiles now open the channel directly.");
                    } else {
                        prefs.edit().putBoolean("adbOk", false).apply();
                        new AlertDialog.Builder(this, R.style.DialogTheme)
                                .setTitle("Couldn't connect")
                                .setMessage(err == null ? "No answer from the Fire TV." : err)
                                .setPositiveButton("Try again", (d, w) -> testAdb())
                                .setNegativeButton("Close", null)
                                .show();
                    }
                });
    }

    final java.util.concurrent.ExecutorService avatarExec = java.util.concurrent.Executors.newFixedThreadPool(2);

    /** Best effort: channel picture from the public channel page, cached. */
    void loadAvatar(Channel c, ImageView into) {
        String akey = c.avatarKey();
        String page = c.pageUrl();
        if (akey.isEmpty() || page == null) return;
        String cachedUrl = prefs.getString("avatar_" + akey, null);
        if (cachedUrl != null && !cachedUrl.isEmpty()) {
            showAvatar(cachedUrl, into);
            return;
        }
        if (cachedUrl != null) return; // looked before, none found
        avatarExec.execute(() -> {
            String found = "";
            try {
                java.net.HttpURLConnection conn = (java.net.HttpURLConnection)
                        new java.net.URL(page).openConnection();
                conn.setConnectTimeout(5000);
                conn.setReadTimeout(8000);
                conn.setRequestProperty("User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36");
                conn.setRequestProperty("Accept-Language", "en-GB,en;q=0.9");
                conn.setRequestProperty("Cookie", "SOCS=CAI; CONSENT=YES+1");
                try (java.io.InputStream in = conn.getInputStream()) {
                    java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                    byte[] b = new byte[16384];
                    int n;
                    java.util.regex.Pattern pat = java.util.regex.Pattern.compile(
                            "<meta property=\"og:image\" content=\"([^\"]+)\"");
                    while ((n = in.read(b)) > 0 && bo.size() < 800000) {
                        bo.write(b, 0, n);
                        java.util.regex.Matcher m = pat.matcher(bo.toString("UTF-8"));
                        if (m.find()) {
                            found = m.group(1).replace("&amp;", "&");
                            break;
                        }
                    }
                }
                conn.disconnect();
            } catch (Exception ignored) {
            }
            final String url = found;
            h.post(() -> {
                prefs.edit().putString("avatar_" + akey, url).apply();
                if (!url.isEmpty()) showAvatar(url, into);
            });
        });
    }

    void showAvatar(String url, ImageView into) {
        Bitmap cached = iconCache.get(url);
        if (cached != null) {
            into.setImageBitmap(cached);
            into.setVisibility(View.VISIBLE);
            return;
        }
        ftv.loadBitmap(url, (bmp, err) -> {
            iconCache.put(url, bmp);
            into.setImageBitmap(bmp);
            into.setVisibility(View.VISIBLE);
        });
    }

    /** Tick list of subscriptions; ticked ones show in the Channels tab. */
    void showChannelManager() {
        List<Channel> all = loadChannels();
        if (all.isEmpty()) {
            channelSourcesMenu("Get your YouTube channels");
            return;
        }
        java.util.Set<String> fav = loadFavKeys();
        String[] names = new String[all.size()];
        boolean[] checked = new boolean[all.size()];
        for (int i = 0; i < all.size(); i++) {
            names[i] = all.get(i).title;
            checked[i] = fav.contains(all.get(i).key());
        }
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("Tick your favourite channels")
                .setMultiChoiceItems(names, checked, (d, w, isChecked) -> checked[w] = isChecked)
                .setPositiveButton("Save", (d, w) -> {
                    java.util.Set<String> keys = new java.util.HashSet<>();
                    for (int i = 0; i < all.size(); i++) if (checked[i]) keys.add(all.get(i).key());
                    saveFavKeys(keys);
                    selectTab(2);
                    toast(keys.size() + " favourite channel" + (keys.size() == 1 ? "" : "s"));
                })
                .setNeutralButton("More…", (d, w) -> channelSourcesMenu("Channels"))
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** Where channels come from: YouTube sign-in, a Takeout file, or typed names. */
    void channelSourcesMenu(String title) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add("Add from the YouTube app (Share > TV Remote, no setup)");
        actions.add(this::showShareHelp);
        labels.add("Add a channel by name");
        actions.add(this::askAddChannel);
        if (yt.signedIn()) {
            labels.add("Whole list: refresh from my YouTube account");
            actions.add(this::importFromYouTube);
        } else {
            labels.add("Whole list: sign in with YouTube (needs a one-off Google setup)");
            actions.add(this::signInYouTube);
        }
        labels.add("Whole list: import a Google Takeout file");
        actions.add(this::startImport);
        labels.add("How to get the Takeout file");
        actions.add(this::showTakeoutHelp);
        if (yt.signedIn()) {
            labels.add("Sign out of YouTube");
            actions.add(() -> {
                yt.signOut();
                toast("Signed out of YouTube");
            });
        }
        if (yt.hasClient()) {
            labels.add("Change Google client ID");
            actions.add(this::showYouTubeClientSetup);
        }
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle(title)
                .setItems(labels.toArray(new String[0]), (d, w) -> actions.get(w).run())
                .setNegativeButton("Close", null)
                .show();
    }

    void signInYouTube() {
        if (!yt.hasClient()) {
            showYouTubeClientSetup();
        } else {
            doDeviceSignIn();
        }
    }

    /** One-off: the user's own Google client ID (YouTube only allows sign-in through one). */
    void showYouTubeClientSetup() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        TextView steps = new TextView(this);
        steps.setTextColor(TEXT);
        steps.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        steps.setText("YouTube only lets apps read your subscriptions through Google's official sign-in, "
                + "which needs a free client ID from your own Google Cloud account. One-off, about 5 minutes:\n\n"
                + "1. Tap Open Google Cloud, sign in, create a project (any name, e.g. TV Remote).\n"
                + "2. APIs & Services > Library: search \"YouTube Data API v3\" and Enable it.\n"
                + "3. OAuth consent screen / Google Auth Platform: Get started, app name TV Remote, your email, "
                + "audience External. Under Audience > Test users, add your own Gmail.\n"
                + "4. Credentials (Clients) > Create OAuth client ID > type \"TVs and Limited Input devices\" > Create.\n"
                + "5. Copy the Client ID and Client secret into the boxes below.");
        box.addView(steps);
        EditText id = new EditText(this);
        id.setHint("Client ID (ends .apps.googleusercontent.com)");
        id.setSingleLine(true);
        id.setText(prefs.getString("ytClientId", ""));
        box.addView(id);
        EditText secret = new EditText(this);
        secret.setHint("Client secret");
        secret.setSingleLine(true);
        secret.setText(prefs.getString("ytClientSecret", ""));
        box.addView(secret);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(box);
        AlertDialog d = new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("Sign in with YouTube")
                .setView(sv)
                .setPositiveButton("Save & sign in", null)
                .setNeutralButton("Open Google Cloud", null)
                .setNegativeButton("Cancel", null)
                .create();
        d.setOnShowListener(x -> {
            d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> openUrl(
                    "https://console.cloud.google.com/apis/credentials"));
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String cid = id.getText().toString().trim();
                String sec = secret.getText().toString().trim();
                if (!cid.contains(".apps.googleusercontent.com") || sec.isEmpty()) {
                    toast("Paste both the Client ID and the Client secret");
                    return;
                }
                yt.setClient(cid, sec);
                d.dismiss();
                doDeviceSignIn();
            });
        });
        d.show();
    }

    void openUrl(String url) {
        try {
            startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)));
        } catch (Exception e) {
            toast("No browser found");
        }
    }

    /** Google shows a code; the user enters it at google.com/device; we wait for the approval. */
    void doDeviceSignIn() {
        toast("Asking Google for a sign-in code…");
        yt.startSignIn((dc, err) -> {
            if (dc == null) {
                new AlertDialog.Builder(this, R.style.DialogTheme)
                        .setTitle("Couldn't start sign-in")
                        .setMessage(err + "\n\nCheck the client ID is type \"TVs and Limited Input devices\" "
                                + "and the YouTube Data API v3 is enabled.")
                        .setPositiveButton("OK", null)
                        .setNeutralButton("Change client ID", (x, y) -> showYouTubeClientSetup())
                        .show();
                return;
            }
            java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean();
            AlertDialog d = new AlertDialog.Builder(this, R.style.DialogTheme)
                    .setTitle("Sign in with YouTube")
                    .setMessage("1. Go to  " + dc.url.replace("https://", "") + "\n"
                            + "2. Enter this code:\n\n        " + dc.userCode + "\n\n"
                            + "3. Pick your YouTube account and tap Allow.\n\n"
                            + "This screen carries on by itself once you've allowed it.")
                    .setPositiveButton("Open page", null)
                    .setNeutralButton("Copy code", null)
                    .setNegativeButton("Cancel", (x, y) -> cancelled.set(true))
                    .setCancelable(false)
                    .create();
            d.setOnShowListener(x -> {
                d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                    copyText(dc.userCode);
                    openUrl(dc.url);
                });
                d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> copyText(dc.userCode));
            });
            d.show();
            yt.waitForApproval(dc, cancelled, (ok, err2) -> {
                if (cancelled.get()) return;
                try {
                    d.dismiss();
                } catch (Exception ignored) {
                }
                if (Boolean.TRUE.equals(ok)) {
                    toast("Signed in to YouTube");
                    importFromYouTube();
                } else {
                    new AlertDialog.Builder(this, R.style.DialogTheme)
                            .setTitle("Sign-in didn't finish")
                            .setMessage(err2 + "\n\nIf it says access was blocked, add your Gmail as a test user "
                                    + "on the OAuth consent screen.")
                            .setPositiveButton("OK", null)
                            .show();
                }
            });
        });
    }

    void copyText(String t) {
        android.content.ClipboardManager cm = getSystemService(android.content.ClipboardManager.class);
        if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("code", t));
        toast("Code copied: " + t);
    }

    /** Pull the subscription list from the signed-in account and merge it in. */
    void importFromYouTube() {
        toast("Fetching your YouTube subscriptions…");
        yt.fetchSubscriptions((subs, err) -> {
            if (subs == null) {
                new AlertDialog.Builder(this, R.style.DialogTheme)
                        .setTitle("Couldn't get your subscriptions")
                        .setMessage(err)
                        .setPositiveButton("OK", null)
                        .setNeutralButton("Sign in again", (x, y) -> signInYouTube())
                        .show();
                return;
            }
            List<Channel> all = loadChannels();
            java.util.Map<String, Channel> byKey = new java.util.LinkedHashMap<>();
            for (Channel c : all) byKey.put(c.key(), c);
            SharedPreferences.Editor ed = prefs.edit();
            int added = 0;
            for (YouTubeAccount.Sub sub : subs) {
                Channel c = new Channel();
                c.id = sub.id == null ? "" : sub.id;
                c.title = sub.title;
                if (!byKey.containsKey(c.key())) added++;
                byKey.put(c.key(), c);
                if (!c.id.isEmpty() && sub.thumb != null) ed.putString("avatar_" + c.id, sub.thumb);
            }
            ed.apply();
            saveChannels(new ArrayList<>(byKey.values()));
            toast(subs.size() + " subscriptions (" + added + " new). Tick your favourites.");
            showChannelManager();
        });
    }

    void showShareHelp() {
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("Add from the YouTube app")
                .setMessage("In the YouTube app on this phone, open a channel (or any video from it), tap Share, "
                        + "then pick TV Remote.\n\nThe channel goes straight into your Channels tab as a favourite. "
                        + "Nothing to sign in to or set up.")
                .setPositiveButton("Open YouTube", (d, w) -> {
                    android.content.Intent i = getPackageManager().getLaunchIntentForPackage("com.google.android.youtube");
                    if (i != null) startActivity(i);
                    else openUrl("https://www.youtube.com/");
                })
                .setNegativeButton("Close", null)
                .show();
    }

    @Override
    protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleShare(intent);
    }

    /** A link shared from the YouTube app (channel or video) adds that channel to favourites. */
    void handleShare(android.content.Intent intent) {
        if (intent == null || !android.content.Intent.ACTION_SEND.equals(intent.getAction())) return;
        String text = intent.getStringExtra(android.content.Intent.EXTRA_TEXT);
        intent.setAction(null); // don't add it again on rotation
        if (text == null || !(text.contains("youtube.com") || text.contains("youtu.be"))) {
            failed("that share had no YouTube link in it");
            return;
        }
        addSharedChannel(text);
    }

    void addSharedChannel(String text) {
        showVoiceBanner("Adding channel…");
        avatarExec.execute(() -> {
            String err = null;
            Channel c = new Channel();
            String image = null;
            try {
                java.util.regex.Matcher um = java.util.regex.Pattern.compile("https?://\\S+").matcher(text);
                if (!um.find()) throw new IllegalStateException("No YouTube link in that share");
                String url = um.group();
                String name = null, pageUrl = null;
                java.util.regex.Pattern pHandle = java.util.regex.Pattern.compile("youtube\\.com/(@[^/?#\\s]+)");
                java.util.regex.Pattern pId = java.util.regex.Pattern.compile("youtube\\.com/channel/(UC[\\w-]+)");
                java.util.regex.Pattern pLegacy = java.util.regex.Pattern.compile("youtube\\.com/((?:c|user)/[^/?#\\s]+)");
                java.util.regex.Matcher m;
                if ((m = pHandle.matcher(url)).find()) {
                    c.handle = java.net.URLDecoder.decode(m.group(1), "UTF-8");
                } else if ((m = pId.matcher(url)).find()) {
                    c.id = m.group(1);
                } else if ((m = pLegacy.matcher(url)).find()) {
                    pageUrl = "https://www.youtube.com/" + m.group(1);
                } else {
                    // a video or short: YouTube's public oEmbed says whose it is
                    java.util.regex.Matcher sm = java.util.regex.Pattern.compile("/shorts/([\\w-]+)").matcher(url);
                    if (sm.find()) url = "https://www.youtube.com/watch?v=" + sm.group(1);
                    org.json.JSONObject o = new org.json.JSONObject(webGet(
                            "https://www.youtube.com/oembed?format=json&url=" + java.net.URLEncoder.encode(url, "UTF-8"), 100000));
                    name = o.optString("author_name", null);
                    String au = o.optString("author_url", "");
                    if ((m = pHandle.matcher(au)).find()) c.handle = java.net.URLDecoder.decode(m.group(1), "UTF-8");
                    else if ((m = pId.matcher(au)).find()) c.id = m.group(1);
                    else if (!au.isEmpty()) pageUrl = au;
                }
                if (pageUrl == null) pageUrl = c.pageUrl();
                String page = "";
                try {
                    if (pageUrl != null) page = webGet(pageUrl, 700000);
                } catch (Exception ignored) {
                }
                String ogTitle = metaContent(page, "og:title");
                image = metaContent(page, "og:image");
                if (c.id.isEmpty()) {
                    java.util.regex.Matcher im = java.util.regex.Pattern.compile("\"externalId\":\"(UC[\\w-]{10,})\"").matcher(page);
                    if (im.find()) c.id = im.group(1);
                }
                if (ogTitle != null && !ogTitle.isEmpty()) c.title = ogTitle;
                else if (name != null && !name.isEmpty()) c.title = name;
                else if (!c.handle.isEmpty()) c.title = c.handle;
                else c.title = c.id;
                if (c.title.isEmpty()) throw new IllegalStateException("Couldn't work out which channel that is");
            } catch (Exception e) {
                err = "couldn't add that channel (" + e.getMessage() + ")";
            }
            final String fErr = err;
            final String fImage = image;
            h.post(() -> {
                if (fErr != null) {
                    failed(fErr);
                    return;
                }
                if (fImage != null && !fImage.isEmpty()) prefs.edit().putString("avatar_" + c.avatarKey(), fImage).apply();
                List<Channel> all = loadChannels();
                boolean found = false;
                for (Channel x : all) {
                    if (x.key().equals(c.key()) || (!c.handle.isEmpty() && c.handle.equalsIgnoreCase(x.handle))) {
                        x.title = c.title;
                        if (x.id.isEmpty()) x.id = c.id;
                        if (x.handle.isEmpty()) x.handle = c.handle;
                        found = true;
                    }
                }
                if (!found) all.add(c);
                saveChannels(all);
                java.util.Set<String> fav = loadFavKeys();
                fav.add(c.key());
                saveFavKeys(fav);
                selectTab(2);
                flash("Added " + c.title + " to Channels");
            });
        });
    }

    /** Public YouTube page, with the cookie that skips the EU consent screen. */
    static String webGet(String url, int maxBytes) throws Exception {
        java.net.HttpURLConnection conn = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(10000);
        conn.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36");
        conn.setRequestProperty("Accept-Language", "en-GB,en;q=0.9");
        conn.setRequestProperty("Cookie", "SOCS=CAI; CONSENT=YES+1");
        try (java.io.InputStream in = conn.getInputStream()) {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0 && bo.size() < maxBytes) bo.write(b, 0, n);
            return bo.toString("UTF-8");
        } finally {
            conn.disconnect();
        }
    }

    static String metaContent(String html, String property) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "<meta property=\"" + java.util.regex.Pattern.quote(property) + "\" content=\"([^\"]*)\"").matcher(html);
        if (!m.find()) return null;
        return m.group(1).replace("&amp;", "&").replace("&#39;", "'").replace("&quot;", "\"")
                .replace("&lt;", "<").replace("&gt;", ">");
    }

    void showTakeoutHelp() {
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("Get your subscriptions file")
                .setMessage("1. Open takeout.google.com (button below) signed in with your YouTube account.\n"
                        + "2. Tap Deselect all, then tick \"YouTube and YouTube Music\".\n"
                        + "3. Tap \"All YouTube data included\", untick everything except \"subscriptions\", OK.\n"
                        + "4. Next step > Create export. Google emails you a link, usually within minutes.\n"
                        + "5. Download the zip to this phone, come back here and choose Import. "
                        + "Pick the zip itself, no need to unzip it.")
                .setPositiveButton("Open Takeout", (d, w) -> {
                    try {
                        startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW,
                                android.net.Uri.parse("https://takeout.google.com/")));
                    } catch (Exception e) {
                        toast("No browser found");
                    }
                })
                .setNeutralButton("Import now", (d, w) -> startImport())
                .setNegativeButton("Close", null)
                .show();
    }

    void startImport() {
        android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(android.content.Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        try {
            startActivityForResult(i, REQ_IMPORT);
        } catch (Exception e) {
            toast("No file picker available");
        }
    }

    void askAddChannel() {
        EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setHint("Channel name or @handle");
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(et, new LinearLayout.LayoutParams(-1, -2));
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("Add a channel")
                .setView(box)
                .setPositiveButton("Add", (d, w) -> {
                    String t = et.getText().toString().trim();
                    java.util.regex.Matcher m = java.util.regex.Pattern.compile("youtube\\.com/(@[^/?#]+)").matcher(t);
                    if (m.find()) t = m.group(1);
                    if (t.isEmpty()) return;
                    List<Channel> all = loadChannels();
                    Channel c = new Channel();
                    c.title = t;
                    boolean have = false;
                    for (Channel x : all) {
                        if (x.key().equals(c.key()) || x.title.equalsIgnoreCase(t) || (!x.handle.isEmpty() && x.handle.equalsIgnoreCase(t))) {
                            c = x; // already in the list: just make it a favourite again
                            have = true;
                            break;
                        }
                    }
                    if (!have) {
                        all.add(c);
                        saveChannels(all);
                    }
                    java.util.Set<String> fav = loadFavKeys();
                    fav.add(c.key());
                    saveFavKeys(fav);
                    selectTab(2);
                    flash("Added " + t + " to Channels");
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_IMPORT || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        android.net.Uri uri = data.getData();
        new Thread(() -> {
            String err = null;
            List<Channel> imported = new ArrayList<>();
            try {
                byte[] bytes;
                try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                    java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                    byte[] b = new byte[65536];
                    int n;
                    while ((n = in.read(b)) > 0 && bo.size() < 200_000_000) bo.write(b, 0, n);
                    bytes = bo.toByteArray();
                }
                List<String> csvs = new ArrayList<>();
                if (bytes.length > 1 && bytes[0] == 'P' && bytes[1] == 'K') {
                    try (java.util.zip.ZipInputStream zin =
                                 new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(bytes))) {
                        java.util.zip.ZipEntry ze;
                        while ((ze = zin.getNextEntry()) != null) {
                            String name = ze.getName().toLowerCase();
                            if (!ze.isDirectory() && name.endsWith(".csv")) {
                                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                                byte[] b = new byte[65536];
                                int n;
                                while ((n = zin.read(b)) > 0) bo.write(b, 0, n);
                                String text = bo.toString("UTF-8");
                                if (name.contains("subscri")) csvs.add(0, text);
                                else csvs.add(text);
                            }
                        }
                    }
                } else {
                    csvs.add(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
                }
                for (String csv : csvs) {
                    imported = parseSubscriptionsCsv(csv);
                    if (!imported.isEmpty()) break;
                }
                if (imported.isEmpty()) err = "Couldn't find any channels in that file. Pick the Takeout zip or subscriptions.csv.";
            } catch (Exception e) {
                err = "Couldn't read that file: " + e.getMessage();
            }
            final String fErr = err;
            final List<Channel> fImported = imported;
            h.post(() -> {
                if (fErr != null) {
                    failed(fErr);
                    return;
                }
                List<Channel> all = loadChannels();
                java.util.Set<String> have = new java.util.HashSet<>();
                for (Channel c : all) have.add(c.key());
                int added = 0;
                for (Channel c : fImported) {
                    if (have.add(c.key())) {
                        all.add(c);
                        added++;
                    }
                }
                saveChannels(all);
                toast("Imported " + added + " channel" + (added == 1 ? "" : "s") + ". Now tick your favourites.");
                showChannelManager();
            });
        }, "import-subs").start();
    }

    /** Takeout subscriptions.csv: "Channel Id,Channel Url,Channel Title" (quoted fields allowed). */
    static List<Channel> parseSubscriptionsCsv(String csv) {
        List<Channel> out = new ArrayList<>();
        if (csv.startsWith("\uFEFF")) csv = csv.substring(1);
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < csv.length(); i++) {
            char ch = csv.charAt(i);
            if (quoted) {
                if (ch == '"') {
                    if (i + 1 < csv.length() && csv.charAt(i + 1) == '"') {
                        cell.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    cell.append(ch);
                }
            } else if (ch == '"') {
                quoted = true;
            } else if (ch == ',') {
                row.add(cell.toString());
                cell.setLength(0);
            } else if (ch == '\n' || ch == '\r') {
                if (ch == '\r' && i + 1 < csv.length() && csv.charAt(i + 1) == '\n') i++;
                row.add(cell.toString());
                cell.setLength(0);
                rows.add(row);
                row = new ArrayList<>();
            } else {
                cell.append(ch);
            }
        }
        if (cell.length() > 0 || !row.isEmpty()) {
            row.add(cell.toString());
            rows.add(row);
        }
        if (rows.isEmpty()) return out;
        int idCol = -1, titleCol = -1, urlCol = -1;
        List<String> header = rows.get(0);
        for (int c = 0; c < header.size(); c++) {
            String hname = header.get(c).trim().toLowerCase();
            if (hname.contains("id") && idCol < 0) idCol = c;
            else if (hname.contains("url") && urlCol < 0) urlCol = c;
            else if ((hname.contains("title") || hname.contains("name")) && titleCol < 0) titleCol = c;
        }
        if (titleCol < 0) return out;
        for (int r = 1; r < rows.size(); r++) {
            List<String> cols = rows.get(r);
            if (cols.size() <= titleCol) continue;
            Channel ch = new Channel();
            ch.title = cols.get(titleCol).trim();
            if (idCol >= 0 && cols.size() > idCol) ch.id = cols.get(idCol).trim();
            if (ch.id.isEmpty() && urlCol >= 0 && cols.size() > urlCol) {
                String u = cols.get(urlCol);
                int k = u.indexOf("/channel/");
                if (k >= 0) ch.id = u.substring(k + 9).replaceAll("[/?#].*", "");
            }
            if (!ch.title.isEmpty()) out.add(ch);
        }
        return out;
    }

    void inputPressed() {
        irPress(IrRemote.INPUT, false);
        if (momTv) return; // the pad already moves around Mom's TV
        setTvMode(true);
    }

    void backPressed() {
        if (tvMode) {
            irPress(IrRemote.BACK, false);
            bumpTvMode();
        } else if (momTv) {
            irPress(IrRemote.BACK, false);
        } else {
            ftvAction("back");
        }
    }

    void homePressed() {
        if (tvMode) setTvMode(false);
        if (momTv) irPress(IrRemote.HOME, false);
        else ftvAction("home");
    }

    void menuPressed() {
        if (momTv) irPress(IrRemote.MENU, false);
        else ftvAction("menu");
    }

    void playPausePressed() {
        if (momTv) irPress(IrRemote.PLAY_PAUSE, false);
        else ftvCall(ftv::playPause);
    }

    void setTvMode(boolean on) {
        tvMode = on;
        h.removeCallbacks(leaveTvMode);
        if (on) showStatus("TV menu mode. Tap here when done", AMBER, ST_TVMODE);
        else if (statusKind == ST_TVMODE) clearStatus();
        trackpad.setPadColor(on ? TV_PAD : PAD);
        if (on) {
            trackpad.setHint("TV menu: swipe to move,", "tap for OK");
            dpad.setColors(0xFF4A3B12, 0xFF5A4816);
            h.postDelayed(leaveTvMode, 12000);
        } else {
            trackpad.setHint("Swipe to move,", "tap to select");
            dpad.setColors(BTN, 0xFF4A4A4A);
        }
    }

    void bumpTvMode() {
        h.removeCallbacks(leaveTvMode);
        h.postDelayed(leaveTvMode, 12000);
    }

    void irPress(int key, boolean fromRepeat) {
        if (momTv && momKeyGoesByWifi(key)) {
            if (fromRepeat && gtv.busy()) return;
            buzz();
            gtv.key(MOM_KEYS[key], GoogleTvClient.PRESS, momResult);
            return;
        }
        if (!ir.available()) {
            toast("This phone's IR blaster isn't available to apps");
            return;
        }
        if (!ir.has(key)) {
            failed(momTv && key == IrRemote.PLAY_PAUSE && !gtv.isLinked()
                    ? "play/pause needs Wi-Fi (tap the name at the top), or press OK on the pad"
                    : "this TV has no remote code for that button");
            return;
        }
        if (momTv && fromRepeat && ir.busy()) return;
        buzz();
        ir.send(key);
    }

    void ftvAction(String action) {
        buzz();
        ftvAction(action, true);
    }

    void ftvAction(String action, boolean ignored) {
        if (checkPaired()) ftv.action(action);
    }

    void ftvCall(Runnable r) {
        buzz();
        if (checkPaired()) r.run();
    }

    boolean checkPaired() {
        if (momTv) {
            if (gtv.isLinked()) return true;
            failed("link " + MOM + " over Wi-Fi first (tap the name at the top)");
            return false;
        }
        if (ftv.isPaired()) return true;
        toast("Pair your Fire TV first: tap the name at the top");
        return false;
    }

    void openFireTvSettings() {
        if (momTv) {
            irPress(IrRemote.SETTINGS, false);
            return;
        }
        if (!checkPaired()) return;
        buzz();
        if (!adbReady()) {
            failed("Fire TV settings needs the developer connection (⋮ > Direct links)");
            return;
        }
        adb.shell(ftv.getIp(), "am start -a android.settings.SETTINGS", null, (out, err) -> {
            if (err != null) failed(err);
            else if (out == null || out.contains("Error") || out.contains("Exception")) failed("Fire TV settings wouldn't open");
        });
    }

    /**
     * Comments button. SmartTube remembers the last player button you used, so first push the focus
     * all the way left, step right, then Up twice onto Chat/Comments (Dave's route) and press OK.
     * Default layout: play/pause, previous, next, repeat, speed, picture-in-picture, dimming, comments = 8th.
     */
    void openComments() {
        if (!checkPaired()) return;
        buzz();
        if (!adbReady()) {
            failed("comments need the developer connection (⋮ > Direct links)");
            return;
        }
        int pos = prefs.getInt("commentsPos", 8);
        StringBuilder keys = new StringBuilder();
        for (int i = 0; i < 9; i++) keys.append(" 21");
        StringBuilder rights = new StringBuilder();
        for (int i = 1; i < pos; i++) rights.append(" 22");
        String cmd = "f=$(dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'); "
                + "case \"$f\" in *PlaybackActivity*) ;; *) echo NOVIDEO; exit;; esac; "
                + "input keyevent 20; sleep 0.25; "                  // bring up the player controls
                + "input keyevent" + keys + rights + " 19 19; "  // one burst: reset left, right, up, up
                + "sleep 0.2; echo DONE";
        showVoiceBanner("Opening comments…");
        adb.shell(ftv.getIp(), cmd, null, (out, err) -> {
            if (err != null) failed(err);
            else if (out != null && out.contains("NOVIDEO")) failed("play a video in SmartTube first");
            else if (out == null || !out.contains("DONE")) failed("comments didn't open");
            else {
                // the final OK goes through the Fire TV remote connection, like a real remote press
                ftv.keyed("select");
                endVoiceUi();
            }
        });
    }

    void pickCommentsPosition() {
        String[] opts = new String[12];
        for (int i = 0; i < 12; i++) opts[i] = (i + 1) + (i == 7 ? "  (SmartTube default)" : "");
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("Comments is which button along the player controls? (play/pause = 1)")
                .setSingleChoiceItems(opts, prefs.getInt("commentsPos", 8) - 1, (d, w) -> {
                    prefs.edit().putInt("commentsPos", w + 1).apply();
                    d.dismiss();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }


    void buzz() {
        if (!prefs.getBoolean("vibrate", true) || vibrator == null) return;
        try {
            vibrator.vibrate(VibrationEffect.createOneShot(18, VibrationEffect.DEFAULT_AMPLITUDE));
        } catch (Exception ignored) {
        }
    }

    void toast(String msg) {
        long now = System.currentTimeMillis();
        if (now - lastToast < 1500) return;
        lastToast = now;
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    int ftvState = -1; // the client only reports changes, so keep the last one for switching back

    void onFireTvStatus(int state, String msg) {
        ftvState = state;
        if (momTv) return; // the dot is showing Mom's TV
        int color;
        switch (state) {
            case FireTvClient.ST_OK:
                color = 0xFF43A047;
                break;
            case FireTvClient.ST_WAKING:
                color = AMBER;
                break;
            case FireTvClient.ST_ERROR:
            case FireTvClient.ST_UNPAIRED:
                color = RED;
                break;
            default:
                color = DIM;
        }
        ((GradientDrawable) statusDot.getBackground()).setColor(color);
        if (msg != null) toast(msg);
        if (state == FireTvClient.ST_OK && apps == null) loadApps();
    }

    void updateTitle() {
        title.setText((momTv ? MOM : MY) + " ▾");
    }

    // ------------------------------------------------------------------ keyboard

    // ---- live typing: letters appear on the TV as you type ---------------------------------

    final java.util.concurrent.ExecutorService typingExec = java.util.concurrent.Executors.newSingleThreadExecutor();
    volatile String typedOnTv = "", typedWanted = "";
    volatile boolean typingQueued, warnedNoDelete;
    TextView liveStatus;

    void showKeyboard() {
        if (!checkPaired()) return;
        buzz();
        typedOnTv = "";
        typedWanted = "";
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        TextView hint = new TextView(this);
        hint.setText("Pick a text box on the TV, then type. Letters appear on the TV as you type. "
                + "Enter on your keyboard presses OK.");
        hint.setTextColor(DIM);
        box.addView(hint);
        EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        et.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        box.addView(et);
        liveStatus = new TextView(this);
        liveStatus.setTextColor(DIM);
        liveStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        liveStatus.setText("On TV: nothing yet");
        box.addView(liveStatus);

        AlertDialog d = new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("Type on TV")
                .setView(box)
                .setPositiveButton("OK on TV", null)
                .setNegativeButton("Close", null)
                .create();
        et.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence c, int a, int b, int n) {
            }

            @Override
            public void onTextChanged(CharSequence c, int a, int b, int n) {
            }

            @Override
            public void afterTextChanged(android.text.Editable ed) {
                liveType(ed.toString());
            }
        });
        Runnable pressOk = () -> {
            buzz();
            liveType(et.getText().toString());
            typingExec.execute(() -> {
                try {
                    if (momTv) gtv.keyNow(GoogleTvClient.K_ENTER, GoogleTvClient.PRESS);
                    else ftv.selectNow();
                } catch (Exception e) {
                    h.post(() -> failed("OK didn't reach the TV"));
                }
            });
            d.dismiss();
        };
        et.setOnEditorActionListener((v, actionId, event) -> {
            boolean enter = event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN;
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                    || actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                    || actionId == android.view.inputmethod.EditorInfo.IME_ACTION_GO || enter) {
                pressOk.run();
                return true;
            }
            return false;
        });
        d.setOnShowListener(x -> {
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> pressOk.run());
            et.requestFocus();
            InputMethodManager imm = getSystemService(InputMethodManager.class);
            if (imm != null) imm.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT);
        });
        d.setOnDismissListener(x -> liveStatus = null);
        d.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        d.show();
    }

    /** Remember what the box should say; one background job keeps the TV in step, in order. */
    void liveType(String now) {
        typedWanted = now;
        if (typingQueued) return;
        typingQueued = true;
        typingExec.execute(this::flushTyping);
    }

    /** Works out what changed since the last update: Backspace for removed letters, then type the new ones. */
    void flushTyping() {
        try {
            while (true) {
                typingQueued = false;
                String want = typedWanted, have = typedOnTv;
                if (want.equals(have)) return;
                int p = 0, max = Math.min(want.length(), have.length());
                while (p < max && want.charAt(p) == have.charAt(p)) p++;
                if (p > 0 && Character.isHighSurrogate(want.charAt(p - 1))) p--;
                int deletes = have.codePointCount(p, have.length());
                String add = want.substring(p);
                if (deletes > 0) deleteOnTv(deletes);
                if (!add.isEmpty()) {
                    if (momTv) gtv.typeNow(add);
                    else ftv.typeNow(add);
                }
                typedOnTv = want;
                final String shown = want;
                h.post(() -> {
                    if (liveStatus != null) liveStatus.setText(shown.isEmpty() ? "On TV: (empty)" : "On TV: “" + shown + "”");
                });
            }
        } catch (Exception e) {
            typedOnTv = typedWanted; // don't keep retrying the same letters
            h.post(() -> failed("typing didn't reach the TV"));
        }
    }

    /** Backspace on the TV. Needs the developer connection; the Fire TV remote API has no delete. */
    void deleteOnTv(int count) throws Exception {
        if (momTv) {
            for (int i = 0; i < count; i++) gtv.keyNow(GoogleTvClient.K_DEL, GoogleTvClient.PRESS);
            return;
        }
        if (!adbReady()) {
            if (!warnedNoDelete) {
                warnedNoDelete = true;
                h.post(() -> failed("deleting on the TV needs the developer connection (⋮ > Direct links)"));
            }
            return;
        }
        StringBuilder cmd = new StringBuilder("input keyevent");
        for (int i = 0; i < count; i++) cmd.append(" 67");
        adb.exec(ftv.getIp(), cmd.toString(), 8000);
    }

    // ------------------------------------------------------------------ settings

    void showSettings() {
        if (momTv) {
            showMomSettings();
            return;
        }
        boolean useDpad = prefs.getBoolean("dpadMode", false);
        boolean vib = prefs.getBoolean("vibrate", true);
        boolean volKeys = prefs.getBoolean("volKeys", true);
        boolean useSt = prefs.getBoolean("useSmartTube", true);
        String ip = prefs.getString("ip", null);
        String[] items = {
                "My TV, Fire TV: " + (ftv.isPaired() ? prefs.getString("name", "Fire TV") + " (" + ip + ")" : "not paired"),
                "Control style: " + (useDpad ? "D-Pad" : "Trackpad") + "  (tap to switch)",
                "Vibration: " + (vib ? "On" : "Off"),
                "Phone volume buttons change TV volume: " + (volKeys ? "On" : "Off"),
                "TV IR codes: " + (ir.getCodeSet() == 0 ? "Set A" : "Set B") + "  (tap to test/change)",
                "IR blaster: " + (ir.available() ? "found" : "NOT found"),
                "Voice search opens: " + (useSt ? "SmartTube" : "YouTube app") + "  (tap to switch)",
                "SmartTube app: " + smartTubeLabel(),
                "Voice: " + voiceStatus(),
                "Type a search instead of speaking…",
                "YouTube channels (same as holding Channels)…",
                "Direct links to channels (ADB): " + (prefs.getBoolean("adbOk", false) ? "working" : "not connected yet")
                        + "  (tap for setup)",
                "Comments button position in the player: " + prefs.getInt("commentsPos", 8),
        };
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("Remote settings")
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0:
                            showDevicePicker();
                            break;
                        case 1:
                            prefs.edit().putBoolean("dpadMode", !useDpad).apply();
                            applyControlStyle();
                            break;
                        case 2:
                            prefs.edit().putBoolean("vibrate", !vib).apply();
                            break;
                        case 3:
                            prefs.edit().putBoolean("volKeys", !volKeys).apply();
                            break;
                        case 4:
                            showIrSetPicker();
                            break;
                        case 6:
                            prefs.edit().putBoolean("useSmartTube", !useSt).apply();
                            break;
                        case 7:
                            pickSmartTubeApp();
                            break;
                        case 9:
                            if (checkPaired()) askYouTubeTyped();
                            break;
                        case 10:
                            showChannelManager();
                            break;
                        case 11:
                            showAdbSetup();
                            break;
                        case 12:
                            pickCommentsPosition();
                            break;
                        default:
                            break;
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    void showIrSetPicker() {
        final int first = momTv ? IrRemote.TCL : 0, count = 2;
        final String pref = momTv ? "irSetMom" : "irSet";
        final int[] chosen = {ir.getCodeSet()};
        String[] names = java.util.Arrays.copyOfRange(IrRemote.SET_NAMES, first, first + count);
        AlertDialog d = new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle(momTv ? "TCL IR codes" : "Hisense IR codes")
                .setSingleChoiceItems(names, chosen[0] - first, (di, w) -> chosen[0] = first + w)
                .setPositiveButton("Use this", (di, w) -> {
                    ir.setCodeSet(chosen[0]);
                    prefs.edit().putInt(pref, chosen[0]).apply();
                })
                .setNeutralButton("Test Vol +", null)
                .setNegativeButton("Cancel", null)
                .create();
        d.setOnShowListener(x -> d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            buzz();
            if (!ir.available()) toast("IR blaster not available");
            else ir.send(IrRemote.VOL_UP, chosen[0]);
        }));
        d.show();
    }

    // ------------------------------------------------------------------ Mom's TV (TCL)

    static final String MY = "My TV", MOM = "Mom's TV";

    // id, name, tile colour, text colour, link sent over Wi-Fi, IR button (empty = the remote has none)
    static final String[][] MOM_APPS = {
            {"mom.youtube", "YouTube", "#FFFFFFFF", "#FFFF0000", "https://www.youtube.com", "" + IrRemote.YOUTUBE},
            {"mom.netflix", "NETFLIX", "#FFFFFFFF", "#FFE50914", "https://www.netflix.com/title", "" + IrRemote.NETFLIX},
            {"mom.prime", "Prime Video", "#FF1A98FF", "#FFFFFFFF", "https://app.primevideo.com", "" + IrRemote.PRIME},
            {"mom.disney", "Disney+", "#FF0E2D78", "#FFFFFFFF", "https://www.disneyplus.com", "" + IrRemote.DISNEY},
    };

    // Wi-Fi key for each IrRemote button, in its key order. 0 = infrared only (power works from off that way)
    static final int[] MOM_KEYS = {
            0, 0, GoogleTvClient.K_MUTE, GoogleTvClient.K_VOL_UP, GoogleTvClient.K_VOL_DOWN,
            GoogleTvClient.K_CH_UP, GoogleTvClient.K_CH_DOWN, GoogleTvClient.K_UP, GoogleTvClient.K_DOWN,
            GoogleTvClient.K_LEFT, GoogleTvClient.K_RIGHT, GoogleTvClient.K_OK, GoogleTvClient.K_BACK, 0,
            GoogleTvClient.K_HOME, GoogleTvClient.K_MENU, GoogleTvClient.K_SETTINGS, GoogleTvClient.K_REWIND,
            GoogleTvClient.K_PLAY_PAUSE, GoogleTvClient.K_FFWD, 0, 0, 0, 0
    };

    boolean momTv;
    GoogleTvClient gtv;

    final FireTvClient.Callback<Boolean> momResult = (ok, err) -> {
        if (err != null && momTv) failed(err);
    };

    /** Once the TV is linked, buttons go by Wi-Fi (no pointing) unless the IR / Wi-Fi button says otherwise. */
    boolean momWifiButtons() {
        return gtv.isLinked() && prefs.getBoolean("momWifiButtons", true);
    }

    /** Power, Input and the app buttons are always infrared. Play/pause has no TCL infrared code. */
    boolean momKeyGoesByWifi(int key) {
        if (!gtv.isLinked() || MOM_KEYS[key] == 0) return false;
        return momWifiButtons() || (key == IrRemote.PLAY_PAUSE && !ir.has(key));
    }

    /** Points every control at the chosen TV. Nothing moves; the two My TV only buttons just hide. */
    void applyTv() {
        ir.setCodeSet(momTv ? prefs.getInt("irSetMom", IrRemote.TCL) : prefs.getInt("irSet", 0));
        int v = momTv ? View.INVISIBLE : View.VISIBLE;
        moonBtn.setVisibility(v);      // Fire TV sleep
        commentsBtn.setVisibility(v);  // SmartTube comments
        momWayBtn.setVisibility(momTv ? View.VISIBLE : View.INVISIBLE);
        showMomWay();
        ((GradientDrawable) statusDot.getBackground()).setColor(DIM);
        if (!momTv) onFireTvStatus(ftvState, null);
        updateTitle();
        selectTab(currentTab);
    }

    /** The switch shows the way buttons go now: IR (grey) or Wi-Fi (blue). */
    void showMomWay() {
        boolean wifi = momWifiButtons();
        momWayBtn.text(wifi ? "Wi-Fi" : "IR").setFill(wifi ? 0xFF1E6FC4 : BTN);
    }

    void switchMomWay() {
        buzz();
        if (!checkPaired()) return; // Wi-Fi needs the link first
        scanSafety.run(); // let go of rewind / fast forward the way it was pressed
        boolean wifi = !momWifiButtons();
        prefs.edit().putBoolean("momWifiButtons", wifi).apply();
        showMomWay();
        flash("Buttons now go by " + (wifi ? "Wi-Fi" : "infrared"));
    }

    void switchTv(boolean mom) {
        if (momTv == mom) return;
        scanSafety.run();
        if (tvMode) setTvMode(false);
        momTv = mom;
        prefs.edit().putInt("tv", mom ? 1 : 0).apply();
        applyTv();
        if (mom) {
            gtv.warmUp();
            if (!gtv.isLinked() && !prefs.getBoolean("momAsked", false)) {
                prefs.edit().putBoolean("momAsked", true).apply();
                offerMomLink();
            }
        } else {
            gtv.disconnect();
            if (!ftv.isPaired()) {
                showDevicePicker();
                return;
            }
            ftv.warmUp();
            if (apps == null) loadApps();
        }
    }

    /** Tap the name at the top: the list of TVs. */
    void showTvList() {
        String[] items = {
                (momTv ? "" : "✓ ") + MY + "\nFire TV and Hisense",
                (momTv ? "✓ " : "") + MOM + "\nTCL" + (gtv.isLinked() ? ", Wi-Fi linked" : ", infrared"),
        };
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("Which TV?")
                .setItems(items, (d, w) -> switchTv(w == 1))
                .setNeutralButton(momTv ? "Link over Wi-Fi" : "Pair Fire TV", (d, w) -> {
                    if (momTv) findMomTv();
                    else showDevicePicker();
                })
                .setNegativeButton("Close", null)
                .show();
    }

    void onMomTvState(boolean connected) {
        if (momTv) ((GradientDrawable) statusDot.getBackground()).setColor(connected ? 0xFF43A047 : DIM);
    }

    int momScan; // key held for rewind / fast forward, 0 = none
    boolean momScanWifi;
    final Runnable momScanRepeat = new Runnable() {
        @Override
        public void run() {
            if (momScan == 0 || momScanWifi) return;
            if (!ir.busy()) ir.send(momScan);
            h.postDelayed(this, 110);
        }
    };

    /** Rewind / fast forward: tap to skip, hold to keep going. */
    void momScanPress(boolean forward, boolean down) {
        if (down) {
            int key = forward ? IrRemote.FFWD : IrRemote.REWIND;
            momScanWifi = momKeyGoesByWifi(key);
            if (momScanWifi) {
                buzz();
                gtv.key(MOM_KEYS[key], GoogleTvClient.HOLD, momResult);
            } else {
                irPress(key, false);
                if (!ir.available()) return;
                h.postDelayed(momScanRepeat, 400);
            }
            momScan = key;
            h.removeCallbacks(scanSafety);
            h.postDelayed(scanSafety, 15000);
        } else if (momScan != 0) {
            h.removeCallbacks(momScanRepeat);
            h.removeCallbacks(scanSafety);
            if (momScanWifi) gtv.key(MOM_KEYS[momScan], GoogleTvClient.RELEASE, momResult);
            momScan = 0;
        }
    }

    /** Linked: the app's own link over Wi-Fi. Not linked: that app's button on the TCL remote, if it has one. */
    void openMomApp(String[] app) {
        if (gtv.isLinked()) {
            buzz();
            openOnMomTv(app[4], "Opening " + app[1] + "…");
            return;
        }
        int key = Integer.parseInt(app[5]);
        if (ir.available() && !ir.has(key)) failed(app[1] + " needs Wi-Fi (tap the name at the top)");
        else irPress(key, false);
    }

    void openOnMomTv(String url, String status) {
        showVoiceBanner(status);
        gtv.link(url, (ok, err) -> {
            endVoiceUi();
            if (err != null) failed(err);
        });
    }

    void offerMomLink() {
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle(MOM)
                .setMessage("The buttons work now by infrared: point the phone at the TV.\n\n"
                        + "Linking over Wi-Fi means no pointing, and adds voice search, typing, your YouTube channels and play/pause. "
                        + "It works if her TV is a Google TV or Android TV.")
                .setPositiveButton("Link over Wi-Fi", (d, w) -> findMomTv())
                .setNegativeButton("Later", null)
                .show();
    }

    void findMomTv() {
        AlertDialog scanning = new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("Finding " + MOM + "…")
                .setMessage("Turn the TV on, and have this phone on the same Wi-Fi as the TV.")
                .setNegativeButton("Enter IP instead", (d, w) -> askMomIp())
                .create();
        scanning.show();
        GoogleTvDiscovery.scan(this, (list, err) -> {
            if (!scanning.isShowing()) return;
            scanning.dismiss();
            List<String> labels = new ArrayList<>();
            for (Discovery.Device d : list) labels.add("📺 " + d.name + "\n" + d.ip);
            labels.add("Enter IP address manually…");
            new AlertDialog.Builder(this, R.style.DialogTheme)
                    .setTitle(list.isEmpty() ? "No Google TV found on this Wi-Fi" : "Which one is " + MOM + "?")
                    .setItems(labels.toArray(new String[0]), (d, w) -> {
                        if (w >= list.size()) askMomIp();
                        else linkMomTv(list.get(w).ip);
                    })
                    .setNeutralButton("Search again", (d, w) -> findMomTv())
                    .setNegativeButton("Cancel", null)
                    .show();
        });
    }

    void askMomIp() {
        EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT);
        et.setHint("e.g. 192.168.1.50");
        et.setText(prefs.getString("momIp", ""));
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(et, new LinearLayout.LayoutParams(-1, -2));
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle(MOM + " IP address")
                .setMessage("On the TV: Settings > Network & Internet, then select the connected Wi-Fi")
                .setView(box)
                .setPositiveButton("Link", (d, w) -> {
                    String ip = et.getText().toString().trim();
                    if (ip.matches("\\d{1,3}(\\.\\d{1,3}){3}")) linkMomTv(ip);
                    else failed("that doesn't look like an IP address");
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    void linkMomTv(String ip) {
        AlertDialog wait = new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("Connecting…")
                .setMessage("Asking the TV to show a code on screen.")
                .setCancelable(false)
                .create();
        wait.show();
        gtv.startLink(ip, (ok, err) -> {
            wait.dismiss();
            if (err != null) momLinkFailed(ip, err);
            else askMomCode(ip);
        });
    }

    void momLinkFailed(String ip, String err) {
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("Couldn't link")
                .setMessage("Failed: " + err)
                .setPositiveButton("Try again", (d, w) -> linkMomTv(ip))
                .setNegativeButton("Cancel", null)
                .show();
    }

    void askMomCode(String ip) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        et.setHint("6 letters and numbers");
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        et.setGravity(Gravity.CENTER);
        et.setSingleLine(true);
        box.addView(et, new LinearLayout.LayoutParams(-1, -2));
        TextView note = new TextView(this);
        note.setTextColor(DIM);
        box.addView(note);
        AlertDialog d = new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("Enter the code shown on the TV")
                .setView(box)
                .setCancelable(false)
                .setPositiveButton("Link", null)
                .setNegativeButton("Cancel", (di, w) -> gtv.cancelLink())
                .create();
        d.setOnShowListener(x -> {
            View go = d.getButton(AlertDialog.BUTTON_POSITIVE);
            go.setOnClickListener(v -> {
                go.setEnabled(false);
                note.setText("Linking…");
                gtv.finishLink(et.getText().toString().trim(), (ok, err) -> {
                    if (GoogleTvClient.WRONG_CODE.equals(err)) {
                        go.setEnabled(true);
                        note.setText(err);
                        return;
                    }
                    d.dismiss();
                    if (err != null) {
                        momLinkFailed(ip, err);
                        return;
                    }
                    prefs.edit().putString("momIp", ip).putBoolean("momLinked", true)
                            .putBoolean("momWifiButtons", true).apply();
                    gtv.configure(ip, true);
                    gtv.warmUp();
                    showMomWay();
                    flash(MOM + " linked");
                });
            });
            et.requestFocus();
            InputMethodManager imm = getSystemService(InputMethodManager.class);
            if (imm != null) imm.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT);
        });
        d.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        d.show();
    }

    void showMomSettings() {
        boolean useDpad = prefs.getBoolean("dpadMode", false);
        boolean vib = prefs.getBoolean("vibrate", true);
        boolean volKeys = prefs.getBoolean("volKeys", true);
        boolean wifi = momWifiButtons();
        String[] items = {
                MOM + ", Wi-Fi: " + (gtv.isLinked() ? "linked (" + gtv.getIp() + ")" : "not linked") + "  (tap to link)",
                "Buttons go by: " + (wifi ? "Wi-Fi" : "Infrared") + "  (tap to switch)",
                "TV IR codes: " + IrRemote.SET_NAMES[ir.getCodeSet()] + "  (tap to test/change)",
                "IR blaster: " + (ir.available() ? "found" : "NOT found"),
                "Control style: " + (useDpad ? "D-Pad" : "Trackpad") + "  (tap to switch)",
                "Vibration: " + (vib ? "On" : "Off"),
                "Phone volume buttons change TV volume: " + (volKeys ? "On" : "Off"),
                "Voice: " + voiceStatus(),
                "Type a YouTube search…",
                "YouTube channels (same as holding Channels)…",
        };
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle(MOM + " settings")
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0:
                            findMomTv();
                            break;
                        case 1:
                            switchMomWay();
                            break;
                        case 2:
                            showIrSetPicker();
                            break;
                        case 4:
                            prefs.edit().putBoolean("dpadMode", !useDpad).apply();
                            applyControlStyle();
                            break;
                        case 5:
                            prefs.edit().putBoolean("vibrate", !vib).apply();
                            break;
                        case 6:
                            prefs.edit().putBoolean("volKeys", !volKeys).apply();
                            break;
                        case 8:
                            if (checkPaired()) askYouTubeTyped();
                            break;
                        case 9:
                            showChannelManager();
                            break;
                        default:
                            break;
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    // ------------------------------------------------------------------ pairing

    void showDevicePicker() {
        AlertDialog scanning = new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("Finding Fire TVs…")
                .setMessage("Searching your Wi-Fi. Make sure the Fire TV is switched on.")
                .setNegativeButton("Enter IP instead", (d, w) -> askForIp())
                .create();
        scanning.show();
        Discovery.scan(this, (list, err) -> {
            if (!scanning.isShowing()) return;
            scanning.dismiss();
            List<String> labels = new ArrayList<>();
            for (Discovery.Device d : list) {
                labels.add((d.amazon ? "📺 " : "") + d.name + "\n" + d.ip);
            }
            labels.add("Enter IP address manually…");
            new AlertDialog.Builder(this, R.style.DialogTheme)
                    .setTitle(list.isEmpty() ? "No Fire TV found" : "Choose your Fire TV")
                    .setItems(labels.toArray(new String[0]), (d, which) -> {
                        if (which >= list.size()) {
                            askForIp();
                        } else {
                            Discovery.Device dev = list.get(which);
                            startPairing(dev.ip, dev.name, dev.mac);
                        }
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
        });
    }

    void askForIp() {
        EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT);
        et.setHint("e.g. 192.168.1.50");
        String cur = prefs.getString("ip", "");
        et.setText(cur);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(et, new LinearLayout.LayoutParams(-1, -2));
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("Fire TV IP address")
                .setMessage("On the Fire TV: Settings > My Fire TV > About > Network")
                .setView(box)
                .setPositiveButton("Pair", (d, w) -> {
                    String ip = et.getText().toString().trim();
                    if (!ip.matches("\\d{1,3}(\\.\\d{1,3}){3}")) {
                        toast("That doesn't look like an IP address");
                        return;
                    }
                    startPairing(ip, null, null);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    void startPairing(String ip, String name, String mac) {
        AlertDialog wait = new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("Connecting…")
                .setMessage("Asking the Fire TV to show a PIN on screen.")
                .setCancelable(false)
                .create();
        wait.show();
        ftv.requestPin(ip, "TV Remote (" + Build.MODEL + ")", (ok, err) -> {
            wait.dismiss();
            if (!Boolean.TRUE.equals(ok)) {
                new AlertDialog.Builder(this, R.style.DialogTheme)
                        .setTitle("Couldn't connect")
                        .setMessage(err)
                        .setPositiveButton("Try again", (d, w) -> startPairing(ip, name, mac))
                        .setNegativeButton("Cancel", null)
                        .show();
                return;
            }
            askForPin(ip, name, mac);
        });
    }

    void askForPin(String ip, String name, String mac) {
        EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setHint("4-digit PIN");
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        et.setGravity(Gravity.CENTER);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(et, new LinearLayout.LayoutParams(-1, -2));
        AlertDialog d = new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("Enter the PIN shown on your TV")
                .setView(box)
                .setPositiveButton("Pair", (di, w) -> {
                    String pin = et.getText().toString().trim();
                    AlertDialog wait = new AlertDialog.Builder(this, R.style.DialogTheme)
                            .setMessage("Pairing…").setCancelable(false).create();
                    wait.show();
                    ftv.verifyPin(ip, pin, (token, err) -> {
                        wait.dismiss();
                        if (token == null) {
                            new AlertDialog.Builder(this, R.style.DialogTheme)
                                    .setTitle("Pairing failed")
                                    .setMessage(err)
                                    .setPositiveButton("Try again", (x, y) -> startPairing(ip, name, mac))
                                    .setNegativeButton("Cancel", null)
                                    .show();
                            return;
                        }
                        String keepMac = mac;
                        if (keepMac == null && ip.equals(prefs.getString("ip", null))) {
                            keepMac = prefs.getString("mac", null);
                        }
                        prefs.edit()
                                .putString("ip", ip)
                                .putString("token", token)
                                .putString("name", name != null && !name.equals(ip) ? name : "Fire TV")
                                .putString("mac", keepMac)
                                .apply();
                        ftv.configure(ip, token, keepMac);
                        updateTitle();
                        apps = null;
                        loadApps();
                        toast("Paired with your Fire TV");
                        onFireTvStatus(FireTvClient.ST_OK, null);
                    });
                })
                .setNegativeButton("Cancel", null)
                .create();
        d.setOnShowListener(x -> {
            et.requestFocus();
            InputMethodManager imm = getSystemService(InputMethodManager.class);
            if (imm != null) imm.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT);
        });
        d.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        d.show();
    }
}
