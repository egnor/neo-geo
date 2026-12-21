# HUD shell

Thin full-screen WebView app for the MotoEye HUD. All game presentation is a web
page served by the pack controller, so this APK should rarely change.

- Build: `mise run build-hud-shell` (set `HUD_SERVER_URL` to change the default URL)
  produces `dev.tmp/hud-shell/hud-shell.apk`. Plain SDK build-tools, no Gradle
  (see `tools/build_apk.py`).
- Install without adb: copy the APK to the HUD's TF card or internal storage over
  MTP, then install it from the on-device app installer.
- Server URL, first match wins: intent extra `url`; first line of
  `Android/data/io.github.egnor.neogeo.hudshell/files/url.txt` (writable over MTP,
  appears after first launch); the build-time default.
- Unreachable server shows "WAITING FOR PACK" and retries every 3 s.
  Back exits; long-press Back reloads.
- WebView remote debugging is on, for `chrome://inspect` once adb works.
- Signed with `tools/dev-keystore.jks` (password `android`), a throwaway dev key
  committed so every machine builds upgrade-compatible APKs.
- Stock WebView is Chromium 66: keep page JS to ES2017 until the update below is
  proven on the device.

## Updating the WebView

`mise run fetch-webview` downloads LineageOS's prebuilt Chromium 138 WebView (the
last release line for Android 9; same `com.android.webview` package) and re-signs
it with the public AOSP testkey, which is what the stock WebView is signed with.

- Install: `adb install -r dev.tmp/webview/webview-138-testkey.apk` (244 MB, slow).
- Check: `adb shell dumpsys webviewupdate` should show version 138 as current;
  the test page's corner readout shows `chrome 138` after the shell restarts.
- Revert: `adb uninstall com.android.webview` drops the update and returns to the
  stock Chromium 66 in /system.
