package io.github.egnor.neogeo.adbunlock;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.Base64;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Turns on USB debugging and authorizes host adb keys, standing in for the
 * Developer Options toggle and the "Allow USB debugging?" prompt.
 *
 * Runs as the system user, so it may write secure settings and call the
 * hidden IUsbManager.allowUsbDebugging(). system_server only accepts a key
 * whose fingerprint matches the connection adbd has pending, so press
 * "Authorize" after `adb devices` shows the HUD as unauthorized.
 *
 * Host keys come from BuildDefaults.ADB_KEY (baked in at build time) and from
 * any adbkey.pub found in the places listed by keyFiles().
 */
public class MainActivity extends Activity {
    private static final String TAG = "AdbUnlock";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView status;
    private ScrollView scroll;
    private final StringBuilder log = new StringBuilder();

    private final Runnable refresher = new Runnable() {
        @Override public void run() {
            refresh();
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(16, 8, 16, 8);
        col.setBackgroundColor(Color.BLACK);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(button("Enable adb", new View.OnClickListener() {
            @Override public void onClick(View v) { setAdb(true); }
        }));
        row.addView(button("Authorize", new View.OnClickListener() {
            @Override public void onClick(View v) { authorize(); }
        }));
        row.addView(button("Disable adb", new View.OnClickListener() {
            @Override public void onClick(View v) { setAdb(false); }
        }));
        row.addView(button("Clear keys", new View.OnClickListener() {
            @Override public void onClick(View v) { clearKeys(); }
        }));

        status = new TextView(this);
        status.setTextColor(0xff33ff33);
        status.setTypeface(android.graphics.Typeface.MONOSPACE);
        status.setTextSize(TypedValue.COMPLEX_UNIT_PX, 15);
        scroll = new ScrollView(this);
        scroll.addView(status);
        col.addView(scroll, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        col.addView(row);  // buttons at the bottom, under the latest log lines

        setContentView(col);
        row.getChildAt(0).requestFocus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(refresher);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refresher);
        super.onPause();
    }

    private Button button(String label, View.OnClickListener onClick) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(onClick);
        b.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);

        // Unmistakable D-pad focus: solid green with black text, vs. dim outline
        GradientDrawable focused = new GradientDrawable();
        focused.setColor(0xff33ff33);
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(Color.BLACK);
        normal.setStroke(2, 0xff196619);
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[] {android.R.attr.state_focused}, focused);
        bg.addState(new int[] {android.R.attr.state_pressed}, focused);
        bg.addState(new int[] {}, normal);
        b.setBackground(bg);
        b.setTextColor(new ColorStateList(
            new int[][] {{android.R.attr.state_focused}, {android.R.attr.state_pressed}, {}},
            new int[] {Color.BLACK, Color.BLACK, 0xff33ff33}));
        b.setStateListAnimator(null);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(4, 4, 4, 4);
        b.setLayoutParams(lp);
        return b;
    }

    private void setAdb(boolean on) {
        try {
            Settings.Global.putInt(getContentResolver(), Settings.Global.ADB_ENABLED, on ? 1 : 0);
            note("adb_enabled := " + (on ? 1 : 0));
        } catch (Exception e) {
            note("setting adb_enabled failed: " + e);
        }
        refresh();
    }

    private void authorize() {
        List<String> keys = hostKeys();
        if (keys.isEmpty()) {
            note("no host keys: build with ADB_KEY or copy adbkey.pub (see paths above)");
        }
        for (String key : keys) {
            try {
                Object usb = usbService();
                Method m = usb.getClass().getMethod("allowUsbDebugging", boolean.class, String.class);
                m.invoke(usb, true, key);
                note("offered " + fingerprint(key) + " " + comment(key));
            } catch (Exception e) {
                note("allowUsbDebugging failed: " + e);
            }
        }
        note("(system_server only accepts the key adbd has pending; check `adb devices`)");
    }

    private void clearKeys() {
        try {
            Object usb = usbService();
            usb.getClass().getMethod("clearUsbDebuggingKeys").invoke(usb);
            note("cleared /data/misc/adb/adb_keys");
        } catch (Exception e) {
            note("clearUsbDebuggingKeys failed: " + e);
        }
    }

    private static Object usbService() throws Exception {
        IBinder binder = (IBinder) Class.forName("android.os.ServiceManager")
            .getMethod("getService", String.class).invoke(null, "usb");
        return Class.forName("android.hardware.usb.IUsbManager$Stub")
            .getMethod("asInterface", IBinder.class).invoke(null, binder);
    }

    private List<File> keyFiles() {
        List<File> files = new ArrayList<>();
        File own = getExternalFilesDir(null);
        if (own != null) files.add(new File(own, "adbkey.pub"));
        files.add(new File("/sdcard/adbkey.pub"));
        File[] vols = new File("/storage").listFiles();
        if (vols != null) {
            for (File v : vols) files.add(new File(v, "adbkey.pub"));
        }
        return files;
    }

    private List<String> hostKeys() {
        Set<String> keys = new LinkedHashSet<>();
        if (!BuildDefaults.ADB_KEY.trim().isEmpty()) keys.add(BuildDefaults.ADB_KEY.trim());
        for (File f : keyFiles()) {
            try {
                for (String line : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                    if (!line.trim().isEmpty()) keys.add(line.trim());
                }
            } catch (Exception e) {
                // Missing or unreadable; refresh() shows which
            }
        }
        return new ArrayList<>(keys);
    }

    private void refresh() {
        StringBuilder sb = new StringBuilder();
        sb.append("adb_enabled            ")
            .append(Settings.Global.getInt(getContentResolver(), Settings.Global.ADB_ENABLED, -1))
            .append('\n');
        for (String p : new String[] {
                "persist.sys.usb.config", "sys.usb.config", "sys.usb.state",
                "init.svc.adbd", "service.adb.tcp.port", "ro.adb.secure"}) {
            sb.append(String.format("%-22s %s\n", p, sysprop(p)));
        }
        sb.append("uid ").append(android.os.Process.myUid()).append('\n');
        if (!BuildDefaults.ADB_KEY.trim().isEmpty()) {
            sb.append("built-in key ").append(fingerprint(BuildDefaults.ADB_KEY))
                .append(' ').append(comment(BuildDefaults.ADB_KEY)).append('\n');
        }
        for (File f : keyFiles()) {
            sb.append(f.canRead() ? "key file  " : "(no file) ").append(f).append('\n');
        }
        sb.append('\n').append(log);
        status.setText(sb);
        scroll.post(new Runnable() {
            @Override public void run() { scroll.scrollTo(0, status.getHeight()); }
        });
    }

    private void note(String msg) {
        Log.i(TAG, msg);
        log.append(msg).append('\n');
        refresh();
    }

    private static String sysprop(String name) {
        try {
            return (String) Class.forName("android.os.SystemProperties")
                .getMethod("get", String.class).invoke(null, name);
        } catch (Exception e) {
            return "? " + e;
        }
    }

    /** Same fingerprint system_server shows: MD5 of the decoded key blob. */
    private static String fingerprint(String key) {
        try {
            byte[] blob = Base64.decode(key.trim().split("\\s+")[0], Base64.DEFAULT);
            byte[] md5 = MessageDigest.getInstance("MD5").digest(blob);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < md5.length; i++) {
                if (i > 0) sb.append(':');
                sb.append(String.format("%02X", md5[i] & 0xff));
            }
            return sb.toString();
        } catch (Exception e) {
            return "(bad key: " + e + ")";
        }
    }

    private static String comment(String key) {
        String[] parts = key.trim().split("\\s+", 2);
        return parts.length > 1 ? parts[1] : "";
    }
}
