# ADB unlock

Dev tool for the MotoEye HUD: turns on USB debugging and authorizes your host's
adb key, without an OTA. It stands in for Developer Options and the "Allow USB
debugging?" prompt.

It works because the firmware's platform key is the public AOSP test key: the
APK is signed with that key and declares `sharedUserId="android.uid.system"`,
so it runs as the system user. It sets `Settings.Global.ADB_ENABLED` (system_server
then switches USB to `mtp,adb` and saves it in `persist.sys.usb.config`) and calls
the hidden `IUsbManager.allowUsbDebugging()`, which writes `/data/misc/adb/adb_keys`.

## Use

1. On the machine you'll run adb from: `mise run build-adb-unlock`. This bakes in
   `~/.android/adbkey.pub`, or derives it from `~/.android/adbkey` if only that exists
   (run `adb devices` once first if neither does).
   Without it, the app also looks for `adbkey.pub` in its own
   `Android/data/.../files/`, `/sdcard/`, and the root of each `/storage/` volume.
2. Copy `dev.tmp/adb-unlock/adb-unlock.apk` to the HUD and install it from the
   on-device installer, like the HUD shell.
3. Open "ADB Unlock", press **Enable adb**. `sys.usb.state` should become `mtp,adb`.
4. Connect USB and run `adb devices`; the HUD shows as `unauthorized`.
   (SystemUI's own prompt may also appear; accepting it works too.)
5. Press **Authorize**. `adb devices` should now say `device`.
6. Optional: `adb tcpip 5555`, then `adb connect <hud-ip>` for Wi-Fi adb
   (resets on reboot).

The status screen refreshes every second. **Clear keys** empties `adb_keys`;
**Disable adb** turns it back off.

Authorize only works while adbd has that key's connection pending, because
system_server checks the fingerprint. Pressing it again after success appends a
duplicate line to `adb_keys` (harmless).

Never put WebView in this app: WebView refuses to load in system-uid processes.
