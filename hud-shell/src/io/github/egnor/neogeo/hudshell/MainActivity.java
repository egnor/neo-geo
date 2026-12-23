package io.github.egnor.neogeo.hudshell;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Full-screen WebView showing a page served by a pack controller.
 * All game presentation lives in that page; this app should rarely change.
 *
 * There are two states. The scan screen (web == null) lists packs found by mDNS,
 * and picks the last used one by itself unless someone is pressing keys. The page
 * (web != null) must call HudShell.pet() regularly, or we return to the scan screen.
 */
public class MainActivity extends Activity {
    private static final String TAG = "HudShell";
    private static final String LAST_USED = "last_used";
    private static final int GREEN = 0xff33ff33, DIM = 0xff196619;

    private static final long TICK_MS = 200;
    private static final long COUNTDOWN_MS = 2000;
    private static final long KEY_IDLE_MS = 15000;
    private static final long WATCHDOG_MS = 10000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private boolean backHeld;

    // Page state
    private WebView web;
    private boolean watchdog;
    private volatile long lastPet;

    // Scan screen state
    private Discovery discovery;
    private String reason;
    private boolean autoPick;  // allowed on this visit
    private long lastKey;  // 0 if none on this visit; holds off autoPick for a while
    private long countdownStart;  // 0 if not counting down
    private TextView status;
    private LinearLayout list;
    private final Map<String, Button> buttons = new HashMap<>();

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WebView.setWebContentsDebuggingEnabled(true);  // chrome://inspect
        prefs = getPreferences(MODE_PRIVATE);
        if (!showIntentUrl(getIntent())) showScan("Starting up", true);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        showIntentUrl(intent);
    }

    /** For bench use: adb shell am start -n <pkg>/.MainActivity -e url http://... */
    private boolean showIntentUrl(Intent intent) {
        String url = intent.getStringExtra("url");
        if (url == null) return false;
        showPage(url, false);
        return true;
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) web.onResume();
        lastPet = SystemClock.uptimeMillis();  // pages don't run while paused
        if (web == null && discovery == null) startDiscovery();
        handler.post(ticker);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(ticker);
        stopDiscovery();
        countdownStart = 0;
        if (web != null) web.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        closePage();
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    // ---- Keys: long-press Back opens the scan screen, short Back exits

    @Override
    public boolean dispatchKeyEvent(KeyEvent ev) {
        if (web == null && ev.getAction() == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) {
            lastKey = SystemClock.uptimeMillis();
        }
        return super.dispatchKeyEvent(ev);
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent ev) {
        if (code == KeyEvent.KEYCODE_BACK) {
            if (ev.getRepeatCount() == 0) {
                backHeld = false;
            } else {
                if (!backHeld) showScan("Back button held", false);
                backHeld = true;
                return true;
            }
        }
        return super.onKeyDown(code, ev);
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent ev) {
        if (code == KeyEvent.KEYCODE_BACK && backHeld) return true;
        return super.onKeyUp(code, ev);
    }

    // ---- Periodic check, for whichever state is active

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (web == null) {
                updateScan();
            } else if (watchdog && SystemClock.uptimeMillis() - lastPet > WATCHDOG_MS) {
                showScan("Page stopped responding", true);
            }
            handler.postDelayed(this, TICK_MS);
        }
    };

    // ---- Page

    private final class PageApi {
        @JavascriptInterface
        public void pet() { lastPet = SystemClock.uptimeMillis(); }
    }

    private void showPage(String url, boolean useWatchdog) {
        Log.i(TAG, "Loading " + url);
        stopDiscovery();
        closePage();

        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        web.setDefaultFocusHighlightEnabled(false);  // no border around the page
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);  // always fetch fresh from the pack
        s.setUserAgentString(s.getUserAgentString() + " NeoGeoHudShell/" + BuildDefaults.VERSION);
        web.addJavascriptInterface(new PageApi(), "HudShell");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError err) {
                if (req.isForMainFrame()) fail(v, "Load failed: " + err.getDescription());
            }

            @Override
            public void onReceivedHttpError(
                    WebView v, WebResourceRequest req, WebResourceResponse resp) {
                if (req.isForMainFrame()) fail(v, "Load failed: HTTP " + resp.getStatusCode());
            }

            @Override
            public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail detail) {
                fail(v, "Page crashed");
                return true;
            }

            private void fail(WebView v, String why) {
                // Posted, since a WebView can't be destroyed inside its own callback
                handler.post(() -> { if (v == web) showScan(why, true); });
            }
        });

        watchdog = useWatchdog;
        lastPet = SystemClock.uptimeMillis();
        setContentView(web);
        web.requestFocus();
        web.loadUrl(url);
    }

    private void closePage() {
        if (web == null) return;
        WebView old = web;
        web = null;
        setContentView(new View(this));  // detach before destroying
        old.destroy();
    }

    // ---- Scan screen

    private void showScan(String why, boolean allowAutoPick) {
        Log.i(TAG, "Scanning: " + why);
        closePage();
        reason = why;
        autoPick = allowAutoPick;
        lastKey = 0;
        countdownStart = 0;
        buttons.clear();

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(16, 8, 16, 8);
        col.setBackgroundColor(Color.BLACK);
        status = new TextView(this);
        status.setTextColor(GREEN);
        status.setTypeface(Typeface.MONOSPACE);
        status.setTextSize(TypedValue.COMPLEX_UNIT_PX, 20);
        col.addView(status);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        scroll.setFocusable(false);
        scroll.addView(list);
        col.addView(scroll);
        setContentView(col);

        stopDiscovery();
        startDiscovery();
        updateScan();
    }

    private void startDiscovery() {
        discovery = new Discovery();
        discovery.start();
    }

    private void stopDiscovery() {
        if (discovery != null) discovery.stop();
        discovery = null;
    }

    private void updateScan() {
        if (discovery == null) return;
        List<Discovery.Instance> found = discovery.instances();
        String lastUsed = prefs.getString(LAST_USED, null);

        Set<String> names = new HashSet<>();
        for (Discovery.Instance inst : found) names.add(inst.name);
        buttons.entrySet().removeIf(e -> {
            if (names.contains(e.getKey())) return false;
            list.removeView(e.getValue());
            return true;
        });

        Discovery.Instance match = null;
        for (int i = 0; i < found.size(); i++) {
            Discovery.Instance inst = found.get(i);
            if (inst.name.equals(lastUsed)) match = inst;
            Button b = buttons.get(inst.name);
            if (b == null) {
                b = instanceButton();
                buttons.put(inst.name, b);
                list.addView(b, i);
                if (list.findFocus() == null || (lastKey == 0 && inst == match)) b.requestFocus();
            }
            String label = inst.name + "  " + inst.address();
            if (!label.contentEquals(b.getText())) b.setText(label);
            b.setOnClickListener(v -> pick(inst));
        }

        long now = SystemClock.uptimeMillis();
        boolean keysActive = lastKey != 0 && now - lastKey < KEY_IDLE_MS;
        if (!autoPick || keysActive || match == null) {
            countdownStart = 0;
        } else if (countdownStart == 0) {
            countdownStart = now;
        } else if (now - countdownStart >= COUNTDOWN_MS) {
            pick(match);
            return;
        }

        String action;
        if (countdownStart != 0) {
            long secs = (COUNTDOWN_MS - (now - countdownStart) + 999) / 1000;
            action = "Connecting in " + secs + "... (any key cancels)";
        } else if (found.isEmpty()) {
            action = "Scanning for packs...";
        } else {
            action = "Select a pack:";
        }
        String text = "NEO GEO HUD " + BuildDefaults.VERSION + "\n" + reason
            + "\nLast used: " + (lastUsed == null ? "(none)" : lastUsed) + "\n\n" + action;
        if (!text.contentEquals(status.getText())) status.setText(text);
    }

    private void pick(Discovery.Instance inst) {
        prefs.edit().putString(LAST_USED, inst.name).apply();
        showPage("http://" + inst.address() + "/", true);
    }

    private Button instanceButton() {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        b.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        b.setTextSize(TypedValue.COMPLEX_UNIT_PX, 20);
        b.setStateListAnimator(null);

        // Unmistakable D-pad focus: solid green with black text, vs. dim outline
        GradientDrawable focused = new GradientDrawable();
        focused.setColor(GREEN);
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(Color.BLACK);
        normal.setStroke(2, DIM);
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[] {android.R.attr.state_focused}, focused);
        bg.addState(new int[] {}, normal);
        b.setBackground(bg);
        b.setTextColor(new ColorStateList(
            new int[][] {{android.R.attr.state_focused}, {}},
            new int[] {Color.BLACK, GREEN}));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 8, 0, 0);
        b.setLayoutParams(lp);
        return b;
    }
}
