package tv.dumbtv.home;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.tv.TvInputManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SoundEffectConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class Home extends Activity {
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final List<TextView> chips = new ArrayList<>();
    private Config cfg;
    private TvInputManager tv;
    private int applied = -1, appsGeneration;
    private float builtScale;
    private String builtStyle;
    /** Set by Options › Screen saver › Start screen saver. */
    static boolean frameNow;
    /** The open top-bar dropdown, closed when Home is pressed or the screen is left. */
    private Dropdown openPop;
    private PhotoFrame frame;
    private boolean swallowUp;
    private final Runnable idle = this::startFrame;
    private final Runnable frameDone = this::endFrame;
    /** OLED burn-in care: drift, a dimmer screen saver overlay, black after the screen saver. */
    private ScreenCare care;
    private View pageView;
    private boolean resumed, landed, ticking;
    /** A key was pressed since the screen came back; late rows then leave the focus alone. */
    private boolean touched;
    private FrameLayout root;
    private ImageView wall;
    private View shade;
    private TextView greeting, clock, date, focusName;
    private WeatherHeader weatherView;
    private Weather.Report weather;
    private String weatherKey;
    /** When the next fetch is due, and when the shown forecast was fetched (ms). */
    private long weatherAt, weatherGot;
    private boolean fetching;
    private LinearLayout bar;
    private TextView net, sleepChip, nightChip;
    private View nightShade;
    private LinearLayout moveHint;
    private int netColor = Ui.GOOD;
    private final java.util.Map<TextView, String> chipLabels = new java.util.HashMap<>();
    /** Short names every top-bar button shows while the focus is anywhere in the bar. */
    private final java.util.Map<TextView, String> chipNames = new java.util.HashMap<>();
    private ConnectivityManager cm;
    private WifiManager wifi;

    /** Keeps the Wi-Fi chip current; callbacks arrive on a background thread. */
    private final ConnectivityManager.NetworkCallback netWatch = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onAvailable(Network n) {
            ui.post(Home.this::showNet);
        }

        @Override
        public void onLost(Network n) {
            ui.post(Home.this::showNet);
        }

        @Override
        public void onCapabilitiesChanged(Network n, NetworkCapabilities caps) {
            ui.post(Home.this::showNet);
        }
    };
    private Row favs, recent, apps, inputs;
    /** Every row, top to bottom. */
    private Row[] rows;
    private boolean builtGrid;
    private List<String> builtOrder;
    private View glow;
    private GradientDrawable glowBg;
    private int glowColor = GLOW_DEFAULT;
    private Tween glowTween;
    private final java.util.Map<String, Integer> tints = new java.util.HashMap<>();
    private Tile moving;
    private String wallKey;
    /** The glow layer is showing Background › Sky rather than the selected app's color. */
    private boolean skyShown;

    private final BroadcastReceiver packages = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            Uri data = i.getData();
            String pkg = data == null ? null : data.getSchemeSpecificPart();
            // A newly installed app shows in All apps even without a TV banner: most apps
            // installed from outside the Appstore are phone apps, which would otherwise start
            // hidden in App library.
            boolean fresh = Intent.ACTION_PACKAGE_ADDED.equals(i.getAction())
                    && !i.getBooleanExtra(Intent.EXTRA_REPLACING, false);
            loadApps(pkg, fresh);
        }
    };

    private final BroadcastReceiver time = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            tick();
        }
    };

    private final TvInputManager.TvInputCallback inputWatch = new TvInputManager.TvInputCallback() {
        @Override
        public void onInputStateChanged(String id, int state) {
            Integer before = inputStates.put(id, state);
            loadInputs();
            // standby or unplugged -> on: something was just switched on
            if (state == TvInputManager.INPUT_STATE_CONNECTED && before != null
                    && before != TvInputManager.INPUT_STATE_CONNECTED) {
                offerInput(id);
            }
        }

        @Override
        public void onInputAdded(String id) {
            loadInputs();
        }

        @Override
        public void onInputRemoved(String id) {
            loadInputs();
        }

        @Override
        public void onInputUpdated(String id) {
            loadInputs();
        }
    };

    private final class Row {
        final String kind;
        final TextView title;
        int icon;

        /**
         * Options > Row title size and color: text and icon grow together. A decorated Style: the
         * title in its typeface with a flourish in the same color after it, instead of the icon.
         */
        void styleTitle(float s) {
            int color = cfg.titleColor();
            title.setTextColor(color);
            if (Ui.styled()) {
                // the flourish always matches the title it follows
                float size = "deco".equals(Ui.style) ? 19 : 23;
                title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, size * Ui.scale * s);
                title.setCompoundDrawablesRelative(null, null,
                        new Ornament(Ui.style, dp(220 * s), dp(16 * s), color), null);
                title.setCompoundDrawablePadding(dp(16 * s));
                return;
            }
            title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 17 * Ui.scale * s);
            title.setCompoundDrawablesRelative(Icons.of(icon, dp(20 * s), color), null, null, null);
            title.setCompoundDrawablePadding(dp(12 * s));
        }
        /** The row's box: a sideways scroller for one line, a plain frame around a grid. */
        final FrameLayout scroll;
        final ViewGroup strip;
        List<Item> all = new ArrayList<>();

        Row(String kind, String name, int icon, LinearLayout parent) {
            this(kind, name, icon, parent, false);
        }

        Row(String kind, String name, int icon, LinearLayout parent, boolean grid) {
            this.kind = kind;
            int edge = dp(56), bleed = dp(14);
            // spaced capitals, like the group headings in Options; decorated Styles: their face
            boolean caps = !Ui.styled() || "deco".equals(Ui.style);
            title = Ui.text(Home.this, 17, 0xD9FFFFFF, Ui.styled() ? Ui.LIGHT : Ui.MEDIUM);
            title.setText(caps ? name.toUpperCase(Locale.ROOT) : name);
            title.setLetterSpacing("deco".equals(Ui.style) ? 0.2f : caps ? 0.12f : 0.02f);
            title.setGravity(Gravity.CENTER_VERTICAL);
            this.icon = icon;
            title.setCompoundDrawablePadding(dp(12));
            title.setPadding(edge, dp(26), edge, dp(4));
            if (grid) {
                // every app at once, lines that wrap; the page scrolls down through them
                strip = new Grid(Home.this, dp(22), dp(22));
                strip.setPadding(edge, dp(16), edge, dp(10));
                scroll = new FrameLayout(Home.this);
                scroll.setClipChildren(false);
                scroll.setClipToPadding(false);
                scroll.addView(strip, new FrameLayout.LayoutParams(MATCH, WRAP));
                parent.addView(title, titleParams());
                parent.addView(scroll, new LinearLayout.LayoutParams(MATCH, WRAP));
                return;
            }
            LinearLayout line = new LinearLayout(Home.this);
            strip = line;
            strip.setClipChildren(false);
            strip.setClipToPadding(false);
            strip.setPadding(bleed, dp(16), bleed, dp(10));
            scroll = new HorizontalScrollView(Home.this) {
                /** Keeps the focused tile centered, except near either end of the row. */
                @Override
                protected int computeScrollDeltaToGetChildRectOnScreen(Rect r) {
                    if (getChildCount() == 0) return 0;
                    int range = Math.max(0, getChildAt(0).getWidth() - (getWidth() - getPaddingLeft() - getPaddingRight()));
                    int target = Math.max(0, Math.min(range, r.centerX() - getWidth() / 2));
                    return target - getScrollX();
                }

                /**
                 * Left/right inside a row is moved by this view, not by Android's focus search,
                 * so Android plays no navigation sound for it. Play it here when focus moved.
                 */
                @Override
                public boolean executeKeyEvent(KeyEvent e) {
                    int code = e.getKeyCode();
                    boolean side = code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT;
                    View before = side ? findFocus() : null;
                    boolean handled = super.executeKeyEvent(e);
                    if (side && handled && e.getAction() == KeyEvent.ACTION_DOWN && findFocus() != before) {
                        playSoundEffect(SoundEffectConstants.getContantForFocusDirection(
                                code == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT : View.FOCUS_RIGHT));
                    }
                    return handled;
                }
            };
            scroll.setFocusable(false);
            scroll.setHorizontalScrollBarEnabled(false);
            scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
            scroll.setClipChildren(false);
            scroll.setClipToPadding(false);
            scroll.setPadding(edge - bleed, 0, edge - bleed, 0);
            scroll.addView(strip, new FrameLayout.LayoutParams(WRAP, WRAP));
            parent.addView(title, titleParams());
            parent.addView(scroll, new LinearLayout.LayoutParams(MATCH, WRAP));
        }

        /** Full width; Regency: as wide as the words, so the flourish follows them. */
        private LinearLayout.LayoutParams titleParams() {
            return new LinearLayout.LayoutParams(Ui.styled() ? WRAP : MATCH, WRAP);
        }

        void setVisible(boolean on) {
            int v = on ? View.VISIBLE : View.GONE;
            title.setVisibility(v);
            scroll.setVisibility(v);
        }
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Future<List<Item>> catalog = io.submit(() -> Catalog.apps(this));
        cfg = Config.get(this);
        tv = (TvInputManager) getSystemService(Context.TV_INPUT_SERVICE);
        Ui.setup(this, cfg);
        builtScale = cfg.textScale();
        builtStyle = cfg.get(Config.STYLE);
        setContentView(build());
        // going dark waits while the screen saver runs or a menu or dialog has the focus
        care = new ScreenCare(cfg, ui, root, pageView,
                () -> (frame != null && root.getKeepScreenOn()) || !hasWindowFocus());
        inputCard = new InputCard(this, root, ui, this::focusFirst);

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_PACKAGE_ADDED);
        f.addAction(Intent.ACTION_PACKAGE_REMOVED);
        f.addAction(Intent.ACTION_PACKAGE_CHANGED);
        f.addDataScheme("package");
        registerReceiver(packages, f);
        Keeper.start(this);
        if (tv != null) tv.registerCallback(inputWatch, ui);
        cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        // the application context: WifiManager leaks the activity on Android 7 otherwise
        wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (cm != null) cm.registerDefaultNetworkCallback(netWatch);
        showNet();
        firstApps(catalog);
        loadInputs();
    }

    /**
     * Waits for the app list and loads the art of the tiles that fit on screen, so the first
     * frame is complete. After a cold start that frame is what people see first: loading in the
     * background drew the Inputs row alone, focused HDMI 1 for ~0.3 s, then popped the apps and
     * their banners in.
     */
    private void firstApps(Future<List<Item>> catalog) {
        try {
            apps.all = catalog.get();
        } catch (ExecutionException e) {
            loadApps(null, false);
            return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            loadApps(null, false);
            return;
        }
        int fit = getResources().getDisplayMetrics().widthPixels / (cardSize()[0] + dp(18)) + 1;
        List<List<Item>> rows = new ArrayList<>();
        rows.add(Catalog.favorites(cfg, apps.all));
        rows.add(Catalog.visible(cfg, Catalog.APPS, apps.all));
        for (List<Item> row : rows) {
            int left = fit;
            for (Item it : row) {
                if (left-- <= 0) break;
                if (it.artRequested) continue;
                Catalog.art(getPackageManager(), it);
                it.artRequested = true;
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        touched = false;
        Guard.arrived(this);
        cfg.refresh();
        cfg.visited();
        // Fire TV's idle timers follow Options › Screen saver (after a change there, or a reset)
        SystemSaver.apply(this, cfg);
        // the power-on choice the antenna borrowed for Amazon's Live TV, if it was not put back
        AmazonLiveTv.putBack(this);
        if (cfg.textScale() != builtScale || !cfg.get(Config.STYLE).equals(builtStyle) || "grid".equals(cfg.get(Config.APPS_LAYOUT)) != builtGrid
                || !cfg.rowOrder().equals(builtOrder)) {
            // text sizes and the All apps layout are set at build time; rebuilding is simplest
            recreate();
            return;
        }
        if (cfg.version() != applied) apply();
        else {
            background();
            // back from an app: the recently used row moves it to the front
            loadRecent();
        }
        care.start();
        if (frameNow) {
            frameNow = false;
            ui.postDelayed(idle, 600);
        } else {
            resetIdle();
        }
        IntentFilter f = new IntentFilter(Intent.ACTION_TIME_TICK);
        f.addAction(Intent.ACTION_TIME_CHANGED);
        f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        registerReceiver(time, f);
        ticking = true;
        tick();
        // developer aid: `adb shell touch .../files/test-sleep` starts a 1-minute sleep timer
        File sleepTest = new File(cfg.dir, "test-sleep");
        if (sleepTest.isFile() && sleepTest.delete() && Sleep.allowed(this)) {
            Sleep.set(this, 1);
            updateSleepChip();
        }
        // the Home-button watcher on Fire OS 6; a no-op if it runs (or once usage access is new)
        Keeper.start(this);
        // developer aid: `adb shell touch .../files/test-rest` goes dark (screen care) after 3 s
        File restTest = new File(cfg.dir, "test-rest");
        if (restTest.isFile() && restTest.delete()) care.darkIn(3000);
        // developer aid: `adb shell touch .../files/test-input` shows the input card on next return
        File test = new File(cfg.dir, "test-input");
        if (test.isFile() && test.delete() && !inputs.all.isEmpty()) {
            String first = inputs.all.get(0).id;
            ui.postDelayed(() -> offerInput(first), 800);
        }
    }

    @Override
    public void onEnterAnimationComplete() {
        Guard.shown();
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        if (ticking) unregisterReceiver(time);
        ticking = false;
        ui.removeCallbacks(idle);
        closePop();
        care.stop();
        stopFrame();
        inputCard.remove();
        if (moving != null) stopMoving();
    }

    @Override
    protected void onDestroy() {
        // nothing posted by this screen may run after it (recreate() makes a new one)
        ui.removeCallbacksAndMessages(null);
        care.stop();
        if (glowTween != null) glowTween.cancel();
        unregisterReceiver(packages);
        if (tv != null) tv.unregisterCallback(inputWatch);
        if (cm != null) cm.unregisterNetworkCallback(netWatch);
        io.shutdownNow();
        super.onDestroy();
    }

    /**
     * Android 9 keeps a hidden window's GPU context (about 35 MB on this TV) unless memory is
     * critical. Dropping it while an app plays costs one context rebuild on the way back.
     */
    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level < TRIM_MEMORY_UI_HIDDEN || level >= TRIM_MEMORY_COMPLETE) return;
        try {
            Class<?> wmg = Class.forName("android.view.WindowManagerGlobal");
            Object global = wmg.getMethod("getInstance").invoke(null);
            wmg.getMethod("trimMemory", int.class).invoke(global, TRIM_MEMORY_COMPLETE);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // not reachable on this build: the context simply stays
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        closePop();
        if (moving != null) stopMoving();
        if (resumed) focusFirst();
    }

    @Override
    public void onBackPressed() {
        if (inputCard.showing()) {
            inputCard.hide();
            return;
        }
        focusFirst();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        resetIdle();
        touched = true;
        // any key wakes the dark screen (and the screen saver under it) and does nothing else
        if (care.isDark()) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                care.wake();
                if (frame != null) stopFrame();
                resetIdle();
                swallowUp = true;
            }
            return true;
        }
        // any key wakes the screen saver and does nothing else
        if (frame != null) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                stopFrame();
                swallowUp = true;
            }
            return true;
        }
        if (swallowUp && e.getAction() == KeyEvent.ACTION_UP) {
            swallowUp = false;
            return true;
        }
        swallowUp = false;
        if (moving == null) return super.dispatchKeyEvent(e);
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            switch (e.getKeyCode()) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    shift(-1);
                    break;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    shift(1);
                    break;
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    break;
                default:
                    stopMoving();
            }
        }
        return true;
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_MENU) {
            View f = getCurrentFocus();
            if (f instanceof Tile) menu((Tile) f);
            else startActivity(new Intent(this, Options.class));
            return true;
        }
        return super.onKeyDown(code, e);
    }

    /**
     * The scroll position for a focused rect {@code r}: the earliest of the top, the apps row or
     * the inputs row that still shows the row holding {@code r} whole.
     */
    private int rowTarget(ScrollView page, Rect r) {
        View content = page.getChildAt(0);
        List<int[]> rows = rowBlocks(content);
        int[] at = null;
        for (int[] b : rows) {
            if (r.centerY() >= b[0]) at = b;
        }
        if (at == null) return 0;
        int range = Math.max(0, content.getHeight() - page.getHeight());
        int height = page.getHeight(), stop = stopFor(at, rows, height);
        if (at[1] - at[0] > height) {
            // a block taller than the screen (the All apps grid): follow the focused line,
            // showing the title while one of the first lines is focused
            int cur = page.getScrollY();
            stop = Math.min(Math.max(cur, r.bottom + dp(40) - height), r.top - dp(56));
            if (r.top - at[0] < height / 2) stop = at[0];
            else stop = lineStop(content, stop, r);
        }
        return Math.max(0, Math.min(range, stop));
    }

    /**
     * Moves a scroll position inside the All apps grid down to the next grid line, so the top
     * edge never cuts a line of tiles in half under the header. Leaves room for the focus lift;
     * never past the focused tile's own line.
     */
    private int lineStop(View content, int stop, Rect focused) {
        int lift = dp(20);
        for (Row row : rows) {
            if (!(row.strip instanceof Grid) || row.scroll.getVisibility() != View.VISIBLE) continue;
            int best = -1;
            for (int i = 0; i < row.strip.getChildCount(); i++) {
                int top = topIn(row.strip.getChildAt(i), content) - lift;
                if (top >= stop && top <= focused.top && (best < 0 || top < best)) best = top;
            }
            if (best >= 0) return best;
        }
        return stop;
    }

    /** Title top and strip bottom of each visible row, in {@code content}'s coordinates. */
    private List<int[]> rowBlocks(View content) {
        List<int[]> blocks = new ArrayList<>();
        for (Row row : rows) {
            if (row.scroll.getVisibility() != View.VISIBLE) continue;
            blocks.add(new int[] {topIn(row.title, content), topIn(row.scroll, content) + row.scroll.getHeight()});
        }
        return blocks;
    }

    /** The earliest of the top or a row title that shows the whole of {@code at}. */
    private static int stopFor(int[] at, List<int[]> rows, int height) {
        if (height >= at[1]) return 0;
        for (int[] b : rows) {
            if (b[0] <= at[0] && b[0] + height >= at[1]) return b[0];
        }
        return at[0];
    }

    /**
     * When the page is taller than the screen, pads its bottom just enough that every row's stop
     * is reachable. Otherwise the last stop is clamped and the clock above it shows half cut.
     */
    private void fitBottom(ScrollView page) {
        View content = page.getChildAt(0);
        if (content == null || page.getHeight() == 0) return;
        int base = dp(32), height = page.getHeight();
        int natural = content.getHeight() - content.getPaddingBottom() + base;
        int want = base;
        if (natural > height) {
            int last = 0;
            List<int[]> rows = rowBlocks(content);
            for (int[] b : rows) last = Math.max(last, stopFor(b, rows, height));
            want = base + Math.max(0, last + height - natural);
        }
        if (content.getPaddingBottom() != want) {
            content.setPadding(content.getPaddingLeft(), content.getPaddingTop(), content.getPaddingRight(), want);
        }
    }

    /** {@code v}'s top edge in {@code content}'s coordinates. */
    private static int topIn(View v, View content) {
        int y = 0;
        while (v != null && v != content) {
            y += v.getTop();
            v = (View) v.getParent();
        }
        return y;
    }

    private View build() {
        root = new FrameLayout(this) {
            /** Down from the top bar lands on the tile below it, not wherever Android guesses. */
            @Override
            public View focusSearch(View focused, int direction) {
                if (direction == View.FOCUS_DOWN && chips.contains(focused)) {
                    // the first row on screen that has tiles, in the order chosen in Options
                    for (Row row : rows) {
                        if (row.scroll.getVisibility() != View.VISIBLE) continue;
                        View below = nearest(row.strip, focused);
                        if (below != null) return below;
                    }
                }
                // up from the first row goes to the closest top-bar button
                if (direction == View.FOCUS_UP && focused instanceof Tile && focused.getParent() == topStrip()) {
                    View above = nearest(bar, focused);
                    if (above != null) return above;
                }
                // left and right at the end of a row stay put instead of jumping to another row
                if ((direction == View.FOCUS_LEFT || direction == View.FOCUS_RIGHT) && focused instanceof Tile) {
                    View next = super.focusSearch(focused, direction);
                    return next != null && next.getParent() == focused.getParent() ? next : focused;
                }
                // left and right stay inside the top bar instead of dropping into the rows
                if ((direction == View.FOCUS_LEFT || direction == View.FOCUS_RIGHT) && chips.contains(focused)) {
                    int i = bar.indexOfChild(focused) + (direction == View.FOCUS_LEFT ? -1 : 1);
                    return i >= 0 && i < bar.getChildCount() ? bar.getChildAt(i) : focused;
                }
                return super.focusSearch(focused, direction);
            }
        };
        wall = new ImageView(this);
        wall.setScaleType(ImageView.ScaleType.CENTER_CROP);
        root.addView(wall, new FrameLayout.LayoutParams(MATCH, MATCH));
        // Background > Selected app's color: a soft glow in the focused app's color
        glow = new View(this);
        glowBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, glowColors(glowColor));
        glow.setBackground(glowBg);
        root.addView(glow, new FrameLayout.LayoutParams(MATCH, MATCH));
        shade = new View(this);
        root.addView(shade, new FrameLayout.LayoutParams(MATCH, MATCH));

        // Fixed header (greeting, clock, focused name) over a scrolling list of rows.
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        // clips the scrolling rows at their own top edge, so they slide under the header
        page.setPadding(0, dp(32), 0, 0);
        root.addView(page, new FrameLayout.LayoutParams(MATCH, MATCH));
        pageView = page;

        // Header: greeting | top bar; clock + weather | next hours; date | sun line.
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setClipChildren(false);
        head.setClipToPadding(false);
        head.setPadding(dp(56), 0, dp(56), 0);

        LinearLayout top = new LinearLayout(this);
        // the greeting sits on the bottom edge of the top-bar line, right above the time
        top.setGravity(Gravity.BOTTOM);
        top.setClipChildren(false);
        top.setClipToPadding(false);
        // the greeting in the Style's face: Regency in italics like a calling card, Art Deco in
        // spaced capitals like a marquee
        greeting = Ui.text(this, 30, 0xE6FFFFFF, !Ui.styled() ? Ui.MEDIUM : "regency".equals(Ui.style)
                ? android.graphics.Typeface.create(Ui.LIGHT, android.graphics.Typeface.ITALIC) : Ui.LIGHT);
        if ("deco".equals(Ui.style)) {
            greeting.setAllCaps(true);
            greeting.setLetterSpacing(0.15f);
            greeting.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 24 * Ui.scale);
        }
        greeting.setPadding(dp(3), 0, 0, 0);
        top.addView(greeting, new LinearLayout.LayoutParams(0, WRAP, 1f));
        bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setClipChildren(false);
        bar.setClipToPadding(false);
        // No LayoutTransition here: with system animations off (this TV) it can leave a button at
        // its old width for a moment when focus moves quickly, so buttons resize at once.
        bar.addView(chip(Icons.INPUT, "Inputs  \u25BE", "Inputs", this::inputsMenu));
        net = chip(Icons.WIFI, "", "Wi-Fi", v -> openWifi());
        bar.addView(net);
        nightChip = chip(Icons.NIGHT, "Night mode", "Night", v -> toggleNight());
        bar.addView(nightChip);
        sleepChip = chip(Icons.TIMER, "Sleep timer", "Sleep timer", this::sleepMenu);
        bar.addView(sleepChip);
        bar.addView(chip(Icons.SLIDERS, "Options", "Options", v -> startActivity(new Intent(this, Options.class))));
        // "TV settings", not "Settings": next to Options it must be clear this is Fire TV's own
        bar.addView(chip(Icons.GEAR, "TV settings  \u25BE", "TV settings", this::settingsMenu));
        top.addView(bar, new LinearLayout.LayoutParams(WRAP, WRAP));
        head.addView(top, new LinearLayout.LayoutParams(MATCH, WRAP));

        // clock, current weather and the next hours share one line, centered on each other
        LinearLayout middle = new LinearLayout(this) {
            /** The next hours drop off the end when the line is too narrow (large text sizes). */
            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                super.onMeasure(widthSpec, heightSpec);
                // a couple of rounds: dropping hours can change how the rest measures
                for (int round = 0; round < 3 && fit(widthSpec); round++) super.onMeasure(widthSpec, heightSpec);
            }

            /** Fits the next hours to the room left; true when it changed them. */
            private boolean fit(int widthSpec) {
                int used = 0;
                for (int i = 0; i < getChildCount(); i++) {
                    View v = getChildAt(i);
                    LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) v.getLayoutParams();
                    // the stretchy gap between the clock and the weather is room, not content
                    if (v.getVisibility() == View.GONE || p.weight > 0) continue;
                    used += v.getMeasuredWidth() + p.leftMargin + p.rightMargin;
                }
                int room = MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight();
                return weatherView != null && weatherView.fitHours(room - used);
            }
        };
        middle.setGravity(Gravity.CENTER_VERTICAL);
        // baseline alignment would push the columns around and cut the forecast's last line
        middle.setBaselineAligned(false);
        middle.setClipChildren(false);
        middle.setClipToPadding(false);
        clock = Ui.text(this, 64, Ui.TEXT, Ui.LIGHT);
        clock.setSingleLine();
        // A big font keeps empty room above its digits and below the baseline. Negative margins
        // let the line hug the digits, so the greeting and date sit close to the time.
        android.graphics.Paint.FontMetricsInt fm = clock.getPaint().getFontMetricsInt();
        Rect digits = new Rect();
        clock.getPaint().getTextBounds("0", 0, 1, digits);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(WRAP, WRAP);
        clp.topMargin = -Math.max(0, digits.top - fm.ascent);
        clp.bottomMargin = -Math.max(0, fm.descent);
        // the date rides under the clock in its own column, so it stays close however tall the
        // forecast next to it gets
        LinearLayout timeCol = new LinearLayout(this);
        timeCol.setOrientation(LinearLayout.VERTICAL);
        timeCol.setPadding(0, dp(8), 0, 0);
        timeCol.setClipChildren(false);
        timeCol.setClipToPadding(false);
        timeCol.addView(clock, clp);
        date = Ui.text(this, 17, Ui.MUTED, Ui.MEDIUM);
        date.setPadding(dp(3), dp(10), 0, 0);
        // its own width: a vertical LinearLayout would otherwise clip it to the clock's width
        timeCol.addView(date, new LinearLayout.LayoutParams(WRAP, WRAP));
        middle.addView(timeCol);
        // time on the left; all the weather together on the right, ending where the top bar ends
        middle.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        weatherView = new WeatherHeader(this);
        weatherView.addTo(middle);
        head.addView(middle, new LinearLayout.LayoutParams(MATCH, WRAP));

        page.addView(head, new LinearLayout.LayoutParams(MATCH, WRAP));

        focusName = Ui.text(this, 30, Ui.TEXT, Ui.MEDIUM);
        focusName.setSingleLine();
        focusName.setEllipsize(android.text.TextUtils.TruncateAt.END);
        focusName.setPadding(dp(56), dp(18), dp(56), 0);
        focusName.setText(" ");
        page.addView(focusName, new LinearLayout.LayoutParams(MATCH, WRAP));

        ScrollView scroll = new ScrollView(this) {
            /** Scrolls in whole rows: the focused row shows complete, and a row starts at the top edge. */
            @Override
            protected int computeScrollDeltaToGetChildRectOnScreen(Rect r) {
                return rowTarget(this, r) - getScrollY();
            }

            @Override
            protected void onLayout(boolean changed, int l, int t, int r, int b) {
                super.onLayout(changed, l, t, r, b);
                fitBottom(this);
            }

            /**
             * Up and down only move the focus; scrolling follows it. Left to ScrollView, a press
             * with nothing focusable that way scrolls half a screen and leaves rows cut.
             */
            @Override
            public boolean executeKeyEvent(KeyEvent e) {
                switch (e.getKeyCode()) {
                    case KeyEvent.KEYCODE_DPAD_UP:
                    case KeyEvent.KEYCODE_DPAD_DOWN:
                    case KeyEvent.KEYCODE_PAGE_UP:
                    case KeyEvent.KEYCODE_PAGE_DOWN:
                    case KeyEvent.KEYCODE_SPACE:
                        return false;
                    default:
                        return super.executeKeyEvent(e);
                }
            }
        };
        scroll.setFocusable(false);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);
        page.addView(scroll, new LinearLayout.LayoutParams(MATCH, 0, 1f));

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setClipChildren(false);
        column.setClipToPadding(false);
        column.setPadding(0, 0, 0, dp(32));
        scroll.addView(column, new FrameLayout.LayoutParams(MATCH, WRAP));

        // the rows go on the page in the order set in Options › Home screen rows
        builtGrid = "grid".equals(cfg.get(Config.APPS_LAYOUT));
        builtOrder = cfg.rowOrder();
        rows = new Row[builtOrder.size()];
        for (int i = 0; i < rows.length; i++) {
            String kind = builtOrder.get(i);
            Row row = new Row(kind, Catalog.rowTitle(kind), Catalog.rowIcon(kind), column,
                    Catalog.APPS.equals(kind) && builtGrid);
            if (Catalog.FAVS.equals(kind)) favs = row;
            else if (Catalog.RECENT.equals(kind)) recent = row;
            else if (Catalog.APPS.equals(kind)) apps = row;
            else inputs = row;
            rows[i] = row;
        }

        // Night mode: a warm dim over everything (dialogs and the input card stay above it)
        nightShade = new View(this);
        nightShade.setBackgroundColor(Color.argb(120, 24, 11, 0));
        nightShade.setVisibility(View.GONE);
        root.addView(nightShade, new FrameLayout.LayoutParams(MATCH, MATCH));

        // shown while a tile is being moved: which keys do what
        moveHint = new LinearLayout(this);
        moveHint.setGravity(Gravity.CENTER_VERTICAL);
        moveHint.setPadding(dp(22), dp(12), dp(4), dp(12));
        moveHint.setBackground(Ui.round(0xEB16171B, dp(28)));
        moveHint.setElevation(dp(12));
        Ui.hints(moveHint, "\u25C0 \u25B6", "Move", "OK", "Done");
        moveHint.setVisibility(View.GONE);
        FrameLayout.LayoutParams hlp2 = new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        hlp2.bottomMargin = dp(36);
        root.addView(moveHint, hlp2);

        root.getViewTreeObserver().addOnGlobalFocusChangeListener((was, now) -> {
            showFocusName(now);
            if (now instanceof Tile) tintFor(((Tile) now).item);
        });
        return root;
    }

    /** The strip of the first visible row: Favorites, else All apps, else Inputs. */
    private ViewGroup topStrip() {
        for (Row row : rows) {
            if (row.scroll.getVisibility() == View.VISIBLE) return row.strip;
        }
        return null;
    }

    /** Times the tile menu must be opened before its hint stops showing. */
    private static final int MENU_HINT_UNTIL = 3;
    private static final String MENU_USED = "menu.used";

    /**
     * The focused tile's name, large above the rows (App names = At top). Until the tile menu has
     * been used a few times, a quiet "☰ More options" follows the name: hold OK and ☰ are
     * otherwise invisible on the home screen.
     */
    private void showFocusName(View now) {
        boolean top = "focus".equals(cfg.get(Config.LABELS));
        if (now instanceof Tile && top) {
            Tile t = (Tile) now;
            CharSequence name = t.title();
            if (!Catalog.special(t.item) && menuUses() < MENU_HINT_UNTIL) {
                android.text.SpannableStringBuilder b = new android.text.SpannableStringBuilder(name);
                int from = b.length();
                b.append("     \u2630  More options");
                b.setSpan(new android.text.style.RelativeSizeSpan(0.6f), from, b.length(), 0);
                b.setSpan(new android.text.style.ForegroundColorSpan(Ui.MUTED), from, b.length(), 0);
                name = b;
            }
            focusName.setText(name);
            focusName.setVisibility(View.VISIBLE);
        } else {
            focusName.setVisibility(top ? View.INVISIBLE : View.GONE);
        }
    }

    /** The child of {@code strip} horizontally closest to {@code from}, or null when empty. */
    private static View nearest(ViewGroup strip, View from) {
        int[] at = new int[2];
        from.getLocationOnScreen(at);
        int x = at[0] + from.getWidth() / 2;
        View best = null;
        int bestGap = Integer.MAX_VALUE;
        for (int i = 0; i < strip.getChildCount(); i++) {
            View c = strip.getChildAt(i);
            c.getLocationOnScreen(at);
            int gap = Math.abs(at[0] + c.getWidth() / 2 - x);
            if (gap < bestGap) {
                bestGap = gap;
                best = c;
            }
        }
        return best;
    }

    private TextView chip(int icon, String label, String name, View.OnClickListener click) {
        TextView v = Ui.text(this, 15, Ui.TEXT, Ui.MEDIUM);
        v.setTag(icon);
        chipLabels.put(v, label);
        chipNames.put(v, name);
        v.setGravity(Gravity.CENTER);
        v.setMinHeight(dp(44));
        v.setFocusable(true);
        v.setClickable(true);
        v.setOnClickListener(click);
        v.setOnFocusChangeListener((view, has) -> {
            view.animate().scaleX(has ? 1.06f : 1f).scaleY(has ? 1.06f : 1f).setDuration(110).start();
            chipIcon((TextView) view);
            // after the focus has settled: entering or leaving the bar opens or closes every name
            view.post(this::barNames);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WRAP, WRAP);
        lp.leftMargin = dp(10);
        v.setLayoutParams(lp);
        chips.add(v);
        return v;
    }

    /** True while the focus is on a top-bar button. */
    private boolean barFocused() {
        for (TextView c : chips) if (c.isFocused()) return true;
        return false;
    }

    /**
     * Every button's name shows while the focus is in the top bar, so the buttons can be told
     * apart (Options vs TV settings) without stepping onto each one. The greeting on the same
     * line steps aside to make room. Large text keeps names to the focused button only: six
     * names don't fit on the line then.
     */
    private boolean barOpen() {
        return Ui.scale <= 1.05f && barFocused();
    }

    private void barNames() {
        boolean open = barOpen();
        for (TextView c : chips) chipIcon(c);
        if (greeting != null) greeting.setVisibility(open ? View.INVISIBLE : View.VISIBLE);
    }

    /**
     * Top-bar button: icon only, its short name while the focus is in the bar, and its full name
     * (with status) while focused. The icon turns dark on a light accent; the Wi-Fi icon always
     * shows its status color.
     */
    private void chipIcon(TextView v) {
        if (!(v.getTag() instanceof Integer)) return;
        // a running sleep timer keeps its button open with the minutes left, so it is always visible
        int sleepLeft = v == sleepChip ? Sleep.left(cfg) : 0;
        boolean all = barOpen();
        boolean open = v.isFocused() || sleepLeft > 0 || all;
        String label = v.isFocused() ? chipLabels.get(v)
                : sleepLeft > 0 ? sleepLeft + " min"
                : all ? chipNames.get(v) : chipLabels.get(v);
        v.setText(open ? label : "");
        v.setContentDescription(label);
        v.setCompoundDrawablePadding(open ? dp(8) : 0);
        // closed: 12 + 20 + 12 = 44 dp wide, as tall as it is wide, so the icon sits dead center
        v.setPadding(dp(open ? 16 : 12), dp(10), dp(open ? 18 : 12), dp(10));
        // On the accent fill the icon turns dark/white like the text; the Wi-Fi status then moves to
        // a ringed dot after the name, so green never sits on blue.
        int ink = Ui.ink(cfg.accent());
        int color = v.isFocused() ? ink : v == net ? netColor
                : sleepLeft > 0 || v == nightChip && isNight() ? Ui.ACTIVE : Ui.TEXT;
        android.graphics.drawable.Drawable status = null;
        if (open && v == net) {
            GradientDrawable dot = new GradientDrawable();
            dot.setShape(GradientDrawable.OVAL);
            dot.setColor(netColor);
            dot.setStroke(dp(2), ink);
            dot.setBounds(0, 0, dp(14), dp(14));
            status = dot;
        }
        v.setCompoundDrawablesRelative(Icons.of((Integer) v.getTag(), dp(20), color), null, status, null);
    }

    private void apply() {
        applied = cfg.version();
        int accent = cfg.accent();
        for (TextView c : chips) {
            Ui.chipStyle(c, accent, dp(20), Math.max(1, dp(1)));
            chipIcon(c);
        }
        float ts = cfg.titleScale();
        Ui.motion = cfg.get(Config.MOTION);
        for (Row row : rows) row.styleTitle(ts);
        render(favs);
        loadRecent();
        render(apps);
        render(inputs);
        showFocusName(getCurrentFocus());
        background();
        tick();
    }

    /**
     * Rebuilds the app list, keeping loaded art for every package except {@code changed};
     * {@code installed}: it was just installed, so it is shown in All apps.
     */
    private void loadApps(String changed, boolean installed) {
        int generation = ++appsGeneration;
        io.execute(() -> {
            List<Item> list = Catalog.apps(this);
            ui.post(() -> {
                if (generation != appsGeneration || isDestroyed()) return;
                // an updated app may have a new banner, so its glow color is worked out again
                if (changed != null) tints.remove(changed);
                for (Item fresh : list) {
                    for (Item old : apps.all) {
                        if (old.id.equals(fresh.id) && !old.id.equals(changed) && old.artRequested) {
                            fresh.banner = old.banner;
                            fresh.icon = old.icon;
                            fresh.artRequested = true;
                        }
                    }
                }
                apps.all = list;
                if (installed) {
                    for (Item it : list) {
                        if (it.id.equals(changed) && !Catalog.shown(cfg, Catalog.APPS, it)) {
                            Catalog.setShown(cfg, Catalog.APPS, it, true);
                        }
                    }
                }
                render(favs);
                render(apps);
                loadRecent();
            });
        });
    }

    private void loadInputs() {
        inputs.all = Catalog.inputs(this, tv);
        for (Item it : inputs.all) {
            if (!inputStates.containsKey(it.id)) inputStates.put(it.id, it.state);
        }
        render(inputs);
    }

    private void render(Row row) {
        if (moving != null && moving.kind.equals(row.kind)) stopMoving();
        View focused = getCurrentFocus();
        String keep = focused instanceof Tile && ((Tile) focused).kind.equals(row.kind)
                ? ((Tile) focused).item.id : null;
        row.strip.removeAllViews();

        Config.Choice shownSwitch = Catalog.rowSwitch(row.kind);
        List<Item> shown;
        if (shownSwitch != null && !cfg.on(shownSwitch)) {
            // hidden in Options › Home screen layout
            shown = new ArrayList<>();
        } else if (Catalog.FAVS.equals(row.kind)) {
            shown = Catalog.favorites(cfg, apps.all);
            // an empty dock shows one tile that opens the picker, so it is never a dead end
            if (shown.isEmpty() && !apps.all.isEmpty()) shown.add(button(Catalog.ADD, "Add favorites", Icons.STAR));
            // the easy way to change the dock: the same picker, from the end of the row
            else if (!shown.isEmpty()) shown.add(button(Catalog.EDIT, "Edit favorites", Icons.PENCIL));
        } else if (Catalog.RECENT.equals(row.kind)) {
            shown = new ArrayList<>(recentItems);
        } else {
            shown = Catalog.visible(cfg, row.kind, row.all);
            // the way to more apps: the Appstore, and every installed app to pick from
            if (Catalog.APPS.equals(row.kind) && !apps.all.isEmpty()) {
                shown.add(button(Catalog.STORE, "Get more apps", Icons.BAG));
                shown.add(button(Catalog.LIBRARY, "App library", Icons.LIBRARY));
            }
        }
        boolean appRow = !Catalog.INPUTS.equals(row.kind);
        int[] size = cardSize();
        int w = size[0], h = appRow ? size[1] : Math.round(size[1] * 0.56f);
        String labels = cfg.get(Config.LABELS);
        int accent = cfg.accent();
        int index = 0, restore = -1;
        for (Item it : shown) {
            Tile t = new Tile(this, it, row.kind, Catalog.label(cfg, it), w, h, labels, accent);
            t.setOnClickListener(v -> open((Tile) v));
            t.setOnLongClickListener(v -> {
                menu((Tile) v);
                return true;
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WRAP, WRAP);
            lp.rightMargin = dp(22);
            row.strip.addView(t, lp);
            if (it.id.equals(keep)) restore = index;
            index++;
            if (appRow && !it.artRequested && it.intent != null) loadArt(it);
        }
        row.setVisible(!shown.isEmpty());
        if (restore >= 0) {
            row.strip.getChildAt(restore).requestFocus();
        } else if (keep != null && row.strip.getChildCount() > 0) {
            row.strip.getChildAt(0).requestFocus();
        } else if (getCurrentFocus() == null || !landed || (!touched && row == rows[0])) {
            // the top row filled in late (Recently used loads in the background): land there
            focusFirst();
        }
    }

    /** A tile that is a button: a drawn icon over its name. */
    private Item button(String id, String label, int icon) {
        Item it = new Item(id, label, null);
        it.icon = Icons.of(icon, dp(48), Ui.TEXT);
        it.artRequested = true;
        return it;
    }

    private static final int GLOW_DEFAULT = 0xFF2B3A67;

    private static int[] glowColors(int c) {
        return new int[] {c, Ui.mix(c, Config.APP_BASE, 0.62f), Config.APP_BASE};
    }

    /** Fades the glow toward {@code it}'s color; keeps the last one when its art is not loaded yet. */
    private void tintFor(Item it) {
        if (!"app".equals(cfg.get(Config.BACKGROUND))) return;
        Integer target = Catalog.special(it) ? Integer.valueOf(GLOW_DEFAULT) : tints.get(it.id);
        if (target == null) {
            Drawable art = it.banner != null ? it.banner : it.icon;
            if (art == null) return;
            target = Ui.vibrant(art);
            tints.put(it.id, target);
        }
        if (target == glowColor) return;
        if (glowTween != null) glowTween.cancel();
        int from = glowColor, to = target;
        glowColor = to;
        glowTween = Tween.run(500, t -> glowBg.setColors(glowColors(Ui.mix(from, to, t))), null);
    }

    private List<Item> recentItems = new ArrayList<>();
    private int recentGeneration;

    /**
     * The last apps opened, newest first, from UsageStats (the permission the Fire OS 6 Keeper
     * already has). Launchers, settings and this app are left out.
     */
    private void loadRecent() {
        int generation = ++recentGeneration;
        if (!cfg.on(Config.RECENT)) {
            recentItems = new ArrayList<>();
            render(recent);
            return;
        }
        List<Item> all = apps.all;
        // an app hidden from All apps stays out of Recently used too
        List<String> hidden = cfg.list(Catalog.APPS + ".hide");
        io.execute(() -> {
            List<Item> found = new ArrayList<>();
            try {
                android.app.usage.UsageStatsManager usm = (android.app.usage.UsageStatsManager)
                        getSystemService(Context.USAGE_STATS_SERVICE);
                long now = System.currentTimeMillis();
                List<android.app.usage.UsageStats> stats = usm == null ? null
                        : usm.queryUsageStats(android.app.usage.UsageStatsManager.INTERVAL_BEST,
                                now - 14L * 86_400_000L, now);
                java.util.Map<String, Long> last = new java.util.HashMap<>();
                if (stats != null) {
                    for (android.app.usage.UsageStats s : stats) {
                        if (s.getTotalTimeInForeground() < 5_000) continue;
                        Long seen = last.get(s.getPackageName());
                        if (seen == null || s.getLastTimeUsed() > seen) last.put(s.getPackageName(), s.getLastTimeUsed());
                    }
                }
                for (Item it : all) {
                    if (last.containsKey(it.id) && !hidden.contains(it.id) && !it.id.equals(Guard.AMAZON)
                            && !it.id.contains("settings")) {
                        found.add(it);
                    }
                }
                java.util.Collections.sort(found, (a, b) -> Long.compare(last.get(b.id), last.get(a.id)));
                // five, one line of the All apps grid, each name once
                found = Catalog.distinct(found, it -> it.label.toString(), 5);
            } catch (RuntimeException e) {
                android.util.Log.w("dumbtv", "recent apps: " + e);
            }
            List<Item> result = found;
            ui.post(() -> {
                if (generation != recentGeneration || isDestroyed()) return;
                recentItems = result;
                render(recent);
            });
        });
    }

    private void loadArt(Item it) {
        it.artRequested = true;
        io.execute(() -> {
            Catalog.art(getPackageManager(), it);
            ui.post(() -> {
                for (Row row : rows) {
                    for (int i = 0; i < row.strip.getChildCount(); i++) row.strip.getChildAt(i).invalidate();
                }
            });
        });
    }

    private int[] cardSize() {
        switch (cfg.get(Config.TILES)) {
            case "small":
                return new int[] {dp(144), dp(81)};
            case "large":
                return new int[] {dp(224), dp(126)};
            default:
                return new int[] {dp(180), dp(101)};
        }
    }

    private void focusFirst() {
        View first = null;
        for (Row row : rows) {
            row.scroll.scrollTo(0, 0);
            if (first == null) first = row.strip.getChildAt(0);
        }
        landed = apps.strip.getChildCount() > 0;
        if (first == null) first = chips.get(0);
        first.requestFocus();
    }

    private void tick() {
        Date now = new Date();
        clock.setText(Clock.time(cfg.clock24(this), now));
        int hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        greeting.setText(hour >= 4 && hour < 12 ? "Good morning" : hour >= 4 && hour < 17 ? "Good afternoon" : "Good evening");
        date.setText(Clock.date(now));
        // hourly and time-of-day rotations change while the screen stays open; a no-op otherwise
        background();
        weather();
        frameInfo();
        nightShade.setVisibility(isNight() ? View.VISIBLE : View.GONE);
        nightShade.setBackgroundColor(Color.argb(cfg.nightAlpha(), 24, 11, 0));
        updateSleepChip();
        updateNightChip();
    }

    /** The top bar's night button: on or off now, back to the schedule at its next turn. */
    private void toggleNight() {
        long until = cfg.toggleNight();
        boolean on = isNight();
        nightShade.setVisibility(on ? View.VISIBLE : View.GONE);
        nightShade.setBackgroundColor(Color.argb(cfg.nightAlpha(), 24, 11, 0));
        updateNightChip();
        String at = DateFormat.getTimeFormat(this).format(new Date(until));
        Ui.notice(this, (on ? "Night mode on until " : "Night mode off until ") + at, Icons.NIGHT);
        resetIdle();
    }

    private void updateNightChip() {
        if (nightChip == null) return;
        chipLabels.put(nightChip, isNight() ? "Night mode: on" : "Night mode: off");
        chipIcon(nightChip);
    }

    /** Night mode: between the chosen start and end times. */
    private boolean isNight() {
        return cfg.nightNow();
    }

    // ---- sleep timer ----

    private final Runnable sleepTick = this::updateSleepChip;

    private void updateSleepChip() {
        if (sleepChip == null) return;
        int left = Sleep.left(cfg);
        chipLabels.put(sleepChip, Sleep.chip(left));
        chipIcon(sleepChip);
        // the last minutes count down more often than the once-a-minute clock tick
        ui.removeCallbacks(sleepTick);
        if (left > 0 && resumed) ui.postDelayed(sleepTick, left <= 2 ? 10_000 : 30_000);
    }

    /**
     * The sleep timer's dropdown. No timer: a few lengths and "Custom…". A timer running: its time
     * left on top, then add 15 / 30 min, set a new length, or cancel it.
     */
    private void sleepMenu(View anchor) {
        int left = Sleep.left(cfg);
        Dropdown menu = dropdown().heading(left > 0 ? "SLEEP TIMER" : "TURN THE TV OFF IN");
        if (left > 0) {
            TextView big = Ui.text(this, 30, Ui.ACTIVE, Ui.LIGHT);
            big.setText(Sleep.label(left) + " left");
            big.setPadding(dp(16), dp(2), dp(16), dp(10));
            menu.add(big).rule();
            menu.item("Add 15 minutes", () -> chooseSleep(left + 15));
            menu.item("Add 30 minutes", () -> chooseSleep(left + 30));
            menu.item("New length\u2026", () -> customSleep(left));
            menu.item("Cancel the timer", () -> chooseSleep(0));
        } else {
            menu.rule();
            for (int m : Sleep.MINUTES) menu.item(Sleep.label(m), () -> chooseSleep(m));
            menu.item("Custom\u2026", () -> customSleep(60));
        }
        menu.show(anchor);
    }

    /** Any length: hours and minutes picked like a time. */
    private void customSleep(int minutes) {
        TimeChooser.showDuration(this, "Turn the TV off in", Math.max(5, (minutes + 2) / 5 * 5), this::chooseSleep);
    }

    private void chooseSleep(int minutes) {
        if (minutes > 0 && !Sleep.allowed(this)) {
            // Fire OS answers the normal "allow" screen with a dummy: the permission comes from adb
            Help.sleepSetup(this);
            return;
        }
        Sleep.set(this, minutes);
        updateSleepChip();
        Ui.notice(this, minutes == 0 ? "Sleep timer off" : "The TV turns off in " + Sleep.label(minutes), Icons.TIMER);
    }

    // ---- "switch input?" card ----

    private final java.util.Map<String, Integer> inputStates = new java.util.HashMap<>();
    private InputCard inputCard;

    /**
     * Something plugged into an input just turned on: offer to switch to it, only while the
     * home screen is showing.
     */
    private void offerInput(String id) {
        if (!cfg.on(Config.SWITCH) || !resumed) return;
        Item it = null;
        for (Item x : inputs.all) {
            if (x.id.equals(id)) it = x;
        }
        if (it == null || !Catalog.shown(cfg, Catalog.INPUTS, it)) return;
        if (frame != null) stopFrame();
        Item input = it;
        inputCard.show(Catalog.label(cfg, input), cfg.accent(), () -> openInput(input));
    }

    private void background() {
        boolean image = "image".equals(cfg.get(Config.BACKGROUND));
        File file = image ? cfg.wallpaper() : null;
        root.setBackgroundColor(cfg.background());
        String mode = cfg.get(Config.BACKGROUND);
        boolean sky = "sky".equals(mode);
        glow.setVisibility("app".equals(mode) || sky ? View.VISIBLE : View.GONE);
        if (sky) {
            // Background › Sky: the glow layer becomes the sky, top to bottom, updated each minute
            if (glowTween != null) glowTween.cancel();
            java.util.Calendar now = java.util.Calendar.getInstance();
            glowBg.setOrientation(GradientDrawable.Orientation.TOP_BOTTOM);
            glowBg.setColors(Sky.colors(now.get(java.util.Calendar.HOUR_OF_DAY) * 60 + now.get(java.util.Calendar.MINUTE)));
            skyShown = true;
        } else if (skyShown) {
            // back to App color (or another background): the app glow starts from its last color
            skyShown = false;
            glowBg.setOrientation(GradientDrawable.Orientation.TL_BR);
            glowBg.setColors(glowColors(glowColor));
        }
        int dim = Integer.parseInt(cfg.get(Config.DIM));
        shade.setBackgroundColor(file == null ? Color.TRANSPARENT : Color.argb(dim * 255 / 100, 0, 0, 0));
        String key = file == null ? null : file.getPath() + ":" + file.lastModified();
        if (key == null ? wallKey == null : key.equals(wallKey)) return;
        wallKey = key;
        if (file == null) {
            wall.setImageDrawable(null);
            return;
        }
        io.execute(() -> {
            Bitmap b = Images.decode(this, file, getResources().getDisplayMetrics().widthPixels,
                    getResources().getDisplayMetrics().heightPixels, Bitmap.Config.ARGB_8888);
            ui.post(() -> {
                if (key.equals(wallKey)) wall.setImageBitmap(b);
            });
        });
    }

    /**
     * The gear's dropdown. Amazon's own settings grid draws its top row off screen on this TV, so
     * the sections it hides (and the most used ones) open directly from here.
     */
    private void settingsMenu(View anchor) {
        Dropdown menu = dropdown().heading("FIRE TV SETTINGS").rule();
        List<FireSettings.Section> sections = FireSettings.sections(this);
        for (FireSettings.Section sec : sections) {
            menu.item(sec.label, () -> launch(new Intent(sec.action), null));
        }
        if (!sections.isEmpty()) menu.rule();
        menu.item("All Fire TV settings", this::openSettings);
        menu.show(anchor);
    }

    /** A new top-bar dropdown; Home closes it when the screen is left or Home is pressed. */
    private Dropdown dropdown() {
        closePop();
        openPop = new Dropdown(this, cfg.accent());
        return openPop;
    }

    private void openSettings() {
        launch(FireSettings.all(this), null);
    }

    private void closePop() {
        if (openPop != null) openPop.dismiss();
        openPop = null;
    }

    private void resetIdle() {
        ui.removeCallbacks(idle);
        // Fire TV's own timer starts the screen saver (FrameDream) here as in any app, once it
        // follows Options (SystemSaver); the home screen only keeps its own timer without that.
        // No screen saver at night: the TV should be allowed to fall asleep.
        if (SystemSaver.managed(this) || frame != null || !cfg.frameOn() || !resumed || isNight()) return;
        ui.postDelayed(idle, Integer.parseInt(cfg.get(Config.FRAME)) * 60_000L);
    }

    private void startFrame() {
        if (frame != null || !resumed) return;
        // a dialog or the Inputs dropdown is open: wait for the next quiet period
        if (!hasWindowFocus()) {
            resetIdle();
            return;
        }
        if (care.isDark()) return;
        frame = new PhotoFrame(this, io, cfg.dir, cfg.get(Config.FRAME_CLOCK), cfg.get(Config.FRAME_WEATHER));
        care.follow(frame.overlay());
        frame.setAlpha(0f);
        root.addView(frame, new FrameLayout.LayoutParams(MATCH, MATCH));
        PhotoFrame showing = frame;
        Tween.run(900, showing::setAlpha, null);
        frameInfo();
        frame.start();
        // the TV stays on while the frame runs, then sleeps as usual
        root.setKeepScreenOn(true);
        ui.postDelayed(frameDone, Integer.parseInt(cfg.get(Config.FRAME_FOR)) * 60_000L);
    }

    private void endFrame() {
        PhotoFrame.endedAt = System.currentTimeMillis();
        root.setKeepScreenOn(false);
        if (frame != null) frame.pause();
        // the last picture would otherwise sit still until the TV sleeps
        if (care.on()) care.darkIn(0);
    }

    private void stopFrame() {
        ui.removeCallbacks(frameDone);
        root.setKeepScreenOn(false);
        if (frame == null) return;
        // fade back to the home screen; keys work again at once
        PhotoFrame going = frame;
        frame = null;
        care.unfollow(going.overlay());
        going.pause();
        Runnable gone = () -> {
            going.stop();
            root.removeView(going);
        };
        if (resumed) Tween.run(450, t -> going.setAlpha(1 - t), gone);
        else gone.run();
        resetIdle();
    }

    private void frameInfo() {
        if (frame != null) frame.update(cfg, weather);
    }

    /**
     * Refreshes the forecast every 30 min while weather is on; shows or hides the weather views.
     * A failed fetch keeps the last forecast for up to {@link Weather#MAX_AGE_MS} and retries
     * every 5 minutes.
     */
    private void weather() {
        String key = Weather.key(cfg, this);
        long now = System.currentTimeMillis();
        if (key == null || !key.equals(weatherKey) || now - weatherGot > Weather.MAX_AGE_MS) {
            weather = null;
            weatherAt = 0;
        }
        weatherKey = key;
        if (weather == null && key != null) {
            // the screen saver dream may have fetched it while an app was open
            weather = Weather.latest(key);
            if (weather != null) weatherGot = weatherAt = now;
        }
        showWeather();
        if (key == null || fetching || now - weatherAt < 30 * 60_000L) return;
        fetching = true;
        io.execute(() -> {
            Weather.Report r = null;
            try {
                r = Weather.fetch(key);
            } catch (Exception e) {
                android.util.Log.w("dumbtv", "weather: " + e);
            }
            Weather.Report got = r;
            ui.post(() -> {
                fetching = false;
                if (!key.equals(weatherKey)) return;
                long at = System.currentTimeMillis();
                weatherAt = got != null ? at : at - 25 * 60_000L;
                if (got != null) {
                    weather = got;
                    weatherGot = at;
                }
                showWeather();
            });
        });
    }

    private void showWeather() {
        weatherView.show(weather, cfg.get(Config.W_DETAIL));
        frameInfo();
    }

    /** Wi-Fi name (or Ethernet) with a dot: green online, amber no internet, red offline. */
    private void showNet() {
        if (net == null) return;
        Network n = cm == null ? null : cm.getActiveNetwork();
        NetworkCapabilities caps = n == null ? null : cm.getNetworkCapabilities(n);
        String name;
        int color;
        if (caps == null) {
            name = "Not connected";
            color = 0xFFFF5147;
        } else {
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                WifiInfo w = wifi == null ? null : wifi.getConnectionInfo();
                String ssid = w == null ? null : w.getSSID();
                if (ssid != null && ssid.length() > 1 && ssid.startsWith("\"") && ssid.endsWith("\"")) {
                    ssid = ssid.substring(1, ssid.length() - 1);
                }
                name = ssid == null || ssid.isEmpty() || ssid.contains("unknown ssid") ? "Wi-Fi" : ssid;
            } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                name = "Ethernet";
            } else {
                name = "Connected";
            }
            boolean online = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
            color = online ? Ui.GOOD : Ui.WARN;
            if (!online) name += " \u00B7 No internet";
        }
        // a drawable, not a colored character: Fire OS "high contrast text" repaints text black/white
        chipLabels.put(net, name);
        netColor = color;
        chipIcon(net);
    }

    private void openWifi() {
        launch(FireSettings.wifi(this), null);
    }

    /** The Inputs dropdown under its top-bar button: every shown input, a dot when something is plugged in. */
    private void inputsMenu(View anchor) {
        List<Item> list = Catalog.visible(cfg, Catalog.INPUTS, inputs.all);
        if (list.isEmpty()) {
            Ui.notice(this, "No inputs found", Icons.INPUT);
            return;
        }
        Dropdown menu = dropdown();
        for (Item it : list) {
            boolean live = it.state == TvInputManager.INPUT_STATE_CONNECTED;
            menu.item(Catalog.label(cfg, it).toString(), live ? Ui.dot(Ui.GOOD, dp(10)) : null,
                    () -> openInput(it));
        }
        menu.show(anchor);
    }

    private void open(Tile t) {
        if (Catalog.ADD.equals(t.item.id) || Catalog.EDIT.equals(t.item.id)) {
            Picker.open(this, Picker.FAVS);
            return;
        }
        if (Catalog.LIBRARY.equals(t.item.id)) {
            Picker.open(this, Picker.LIBRARY);
            return;
        }
        if (Catalog.STORE.equals(t.item.id)) {
            Intent store = Catalog.storeIntent(this);
            if (store == null) Ui.notice(this, "The Appstore is not available", Icons.BAG);
            else launch(store, Catalog.APPSTORE);
            return;
        }
        if (Catalog.INPUTS.equals(t.kind)) openInput(t.item);
        else launch(new Intent(t.item.intent), t.item.id);
    }

    /**
     * An HDMI or other input, on our own full-screen input screen (InputScreen says why). The
     * antenna opens in Amazon's Live TV when Options says so and this TV allows it.
     */
    private void openInput(Item input) {
        if (input.tuner && "amazon".equals(cfg.get(Config.ANTENNA)) && AmazonLiveTv.available(this)
                && AmazonLiveTv.open(this)) {
            return;
        }
        InputScreen.open(this, input, Catalog.label(cfg, input));
    }

    private void launch(Intent i, String pkg) {
        if (Guard.AMAZON.equals(pkg)) Guard.pause();
        try {
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
        } catch (ActivityNotFoundException | SecurityException e) {
            Ui.notice(this, "That didn't open. Try again, or press Home.", -1);
        }
    }

    private static final String MOVE = "Move", RENAME = "Rename", HIDE = "Hide", INFO = "App info",
            FAV_ADD = "Add to Favorites", FAV_REMOVE = "Remove from Favorites";

    private int menuUses() {
        try {
            return Integer.parseInt(cfg.get(MENU_USED, "0"));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private void menu(Tile t) {
        if (Catalog.special(t.item)) {
            open(t);
            return;
        }
        // the "☰ More options" hint has done its job after a few uses
        int used = menuUses();
        if (used < MENU_HINT_UNTIL) cfg.set(MENU_USED, String.valueOf(used + 1));
        List<String> actions = new ArrayList<>();
        if (Catalog.FAVS.equals(t.kind)) {
            actions.add(MOVE);
            actions.add(FAV_REMOVE);
            actions.add(RENAME);
            actions.add(INFO);
        } else if (Catalog.RECENT.equals(t.kind)) {
            actions.add(Catalog.isFavorite(cfg, t.item) ? FAV_REMOVE : FAV_ADD);
            actions.add(INFO);
        } else if (Catalog.APPS.equals(t.kind)) {
            actions.add(Catalog.isFavorite(cfg, t.item) ? FAV_REMOVE : FAV_ADD);
            actions.add(MOVE);
            actions.add(RENAME);
            actions.add(HIDE);
            actions.add(INFO);
        } else {
            actions.add(MOVE);
            actions.add(RENAME);
            actions.add(HIDE);
        }
        Popup.choose(this, Catalog.label(cfg, t.item).toString(), actions, which -> {
                    switch (actions.get(which)) {
                        case MOVE:
                            if (t.getParent() == null) break;
                            moving = t;
                            t.setMoving(true);
                            moveHint.setVisibility(View.VISIBLE);
                            break;
                        case RENAME:
                            rename(t);
                            break;
                        case HIDE:
                            Catalog.setShown(cfg, t.kind, t.item, false);
                            render(Catalog.APPS.equals(t.kind) ? apps : inputs);
                            Ui.notice(this, Catalog.APPS.equals(t.kind) ? "Hidden. App library brings it back."
                                    : "Hidden. Options › Home screen › Visible inputs brings it back.", Icons.LIBRARY);
                            break;
                        case FAV_ADD:
                            Catalog.setFavorite(cfg, t.item, true);
                            render(favs);
                            Ui.notice(this, "Added to Favorites", Icons.STAR);
                            break;
                        case FAV_REMOVE:
                            Catalog.setFavorite(cfg, t.item, false);
                            render(favs);
                            break;
                        default:
                            launch(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", t.item.id, null)), null);
                    }
                });
    }

    private void rename(Tile t) {
        String key = "name." + t.item.id;
        Popup.input(this, "Rename", Catalog.label(cfg, t.item).toString(), false, 0, "Save", name -> {
            cfg.set(key, name.equals(t.item.label.toString()) ? null : name);
            apply();
        }, new Popup.Action("Original", () -> {
            cfg.set(key, null);
            apply();
        }));
    }

    private void shift(int by) {
        ViewGroup strip = (ViewGroup) moving.getParent();
        int from = strip.indexOfChild(moving), to = from + by;
        if (to < 0 || to >= strip.getChildCount()) return;
        // apps stay in front of the Get more apps / App library buttons
        if (Catalog.special(((Tile) strip.getChildAt(to)).item)) return;
        ViewGroup.LayoutParams lp = moving.getLayoutParams();
        strip.removeViewAt(from);
        strip.addView(moving, to, lp);
        moving.requestFocus();
        moving.playSoundEffect(by < 0 ? SoundEffectConstants.NAVIGATION_LEFT : SoundEffectConstants.NAVIGATION_RIGHT);
    }

    private void stopMoving() {
        Tile t = moving;
        moving = null;
        moveHint.setVisibility(View.GONE);
        t.setMoving(false);
        ViewGroup strip = (ViewGroup) t.getParent();
        if (strip == null) return;
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < strip.getChildCount(); i++) {
            Item it = ((Tile) strip.getChildAt(i)).item;
            if (!Catalog.special(it)) ids.add(it.id);
        }
        Catalog.saveOrder(cfg, t.kind, ids);
        applied = cfg.version();
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }
}
