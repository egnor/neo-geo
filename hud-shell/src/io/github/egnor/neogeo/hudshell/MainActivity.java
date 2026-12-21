package io.github.egnor.neogeo.hudshell;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.http.SslError;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.SslErrorHandler;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Full-screen WebView pointed at the pack controller's web server.
 * All game presentation lives in the served page; this app should rarely change.
 *
 * Server URL, first match wins:
 *   1. intent extra "url" (adb shell am start -n .../.MainActivity -e url http://...)
 *   2. first line of Android/data/io.github.egnor.neogeo.hudshell/files/url.txt (writable over MTP)
 *   3. BuildDefaults.SERVER_URL, set at build time
 */
public class MainActivity extends Activity {
    private static final String TAG = "HudShell";
    private static final long RETRY_MS = 3000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private WebView web;
    private String serverUrl;

    private final Runnable retry = new Runnable() {
        @Override public void run() {
            Log.i(TAG, "Retrying " + serverUrl);
            web.loadUrl(serverUrl);
        }
    };

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        WebView.setWebContentsDebuggingEnabled(true);  // chrome://inspect once adb works
        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        web.setFocusable(true);
        web.setFocusableInTouchMode(true);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);  // dev: always fetch fresh from the pack
        s.setUserAgentString(s.getUserAgentString() + " NeoGeoHudShell/" + BuildDefaults.VERSION);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError err) {
                if (!req.isForMainFrame()) return;
                Log.w(TAG, "Load failed: " + req.getUrl() + ": " + err.getDescription());
                showWaiting(err.getDescription().toString());
            }

            @Override
            public void onReceivedSslError(WebView v, SslErrorHandler h, SslError err) {
                h.cancel();
                showWaiting("TLS error " + err.getPrimaryError());
            }
        });

        setContentView(web);
        hideSystemUi();
        serverUrl = pickUrl(getIntent());
        Log.i(TAG, "Loading " + serverUrl);
        web.loadUrl(serverUrl);
        web.requestFocus();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String url = pickUrl(intent);
        if (!url.equals(serverUrl) || intent.hasExtra("url")) {
            serverUrl = url;
            handler.removeCallbacks(retry);
            Log.i(TAG, "Loading " + serverUrl);
            web.loadUrl(serverUrl);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUi();
    }

    @Override
    protected void onResume() { super.onResume(); web.onResume(); }

    @Override
    protected void onPause() { web.onPause(); super.onPause(); }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(retry);
        web.destroy();
        super.onDestroy();
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent ev) {
        // Long-press Back reloads; plain Back exits (so a broken page can't trap you)
        if (code == KeyEvent.KEYCODE_BACK && ev.getRepeatCount() > 0) {
            if (ev.getRepeatCount() == 1) retry.run();
            return true;
        }
        return super.onKeyDown(code, ev);
    }

    private String pickUrl(Intent intent) {
        String url = intent != null ? intent.getStringExtra("url") : null;
        if (url != null && !url.trim().isEmpty()) return url.trim();

        File dir = getExternalFilesDir(null);
        if (dir != null) {
            File f = new File(dir, "url.txt");
            try {
                for (String line : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                    if (!line.trim().isEmpty()) return line.trim();
                }
            } catch (Exception e) {
                Log.i(TAG, "No URL override in " + f + " (" + e + ")");
            }
        }
        return BuildDefaults.SERVER_URL;
    }

    private void showWaiting(String why) {
        String html = "<html><body style='background:#000;color:#0f0;font:20px monospace;"
            + "display:flex;align-items:center;justify-content:center;height:100%;margin:0'>"
            + "<div>WAITING FOR PACK<br><small>" + escape(serverUrl) + "<br>" + escape(why)
            + "</small></div></body></html>";
        web.loadDataWithBaseURL(null, html, "text/html", "utf-8", null);
        handler.removeCallbacks(retry);
        handler.postDelayed(retry, RETRY_MS);
    }

    private void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            | View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
