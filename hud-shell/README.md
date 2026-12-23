# HUD shell

Thin full-screen WebView app for the MotoEye HUD. All game presentation is a web
page served by the pack controller, so this APK should rarely change.

- Build: `mise run build-hud-shell` produces `dev.tmp/hud-shell/hud-shell.apk`.
  Plain SDK build-tools, no Gradle (see `tools/build_apk.py`).
- Install without adb: copy the APK to the HUD's TF card or internal storage over
  MTP, then install it from the on-device app installer.
- WebView remote debugging is on, for `chrome://inspect` once adb works.
- Signed with `tools/dev-keystore.jks` (password `android`), a throwaway dev key
  committed so every machine builds upgrade-compatible APKs.
- Stock WebView is Chromium 66, which limits page JS to ES2017. The update below
  works on the device and lifts that.

## Finding a pack

The shell has a scan screen and a page, and moves between them:

- **Scan screen**: lists every `_neo-geo._tcp` mDNS service, rescanning every 2 s.
  It appears at startup, on a long press of Back, and whenever a page fails to
  load, crashes, or trips the watchdog. The top lines say why it appeared.
- If the last used instance (by name) is in the list, it's picked after a 2 s
  countdown. Any keypress cancels that until 15 s pass without another, so stray
  presses can't strand a player here. Arriving by long-press Back turns it off.
- Picking an instance loads `http://<ip>:<port>/` and starts the watchdog.
- **Watchdog**: the page must call `HudShell.pet()` at least every 10 s. Pages
  should do that from their draw loop and only while they're receiving data, so
  that it covers hangs, dead links, and bad loads. To force a rescan, stop petting.
- A short press of Back exits.

For bench use, this skips the scan and the watchdog, so any page works and
DevTools breakpoints don't cause a reload:

    adb shell am start -n io.github.egnor.neogeo.hudshell/.MainActivity -e url http://host:port/

To advertise from something other than `hud-web/serve.py`, for example with Avahi:

    avahi-publish -s kit-3 _neo-geo._tcp 8080

`Discovery.java` is plain Java, so it can check the network from a desktop:

    java hud-shell/src/io/github/egnor/neogeo/hudshell/Discovery.java

## Updating the WebView

`mise run fetch-webview` downloads LineageOS's prebuilt Chromium 138 WebView (the
last release line for Android 9; same `com.android.webview` package) and re-signs
it with the public AOSP testkey, which is what the stock WebView is signed with.

- Install: `adb install -r dev.tmp/webview/webview-138-testkey.apk` (244 MB, slow).
- Check: `adb shell dumpsys webviewupdate` should show version 138 as current;
  the test page's corner readout shows `chrome 138` after the shell restarts.
- Revert: `adb uninstall com.android.webview` drops the update and returns to the
  stock Chromium 66 in /system.
