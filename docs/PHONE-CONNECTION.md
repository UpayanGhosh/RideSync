# Development phone connection

Last verified: 2026-10-25. Device: Samsung SM-S928B, ADB pairing identity `adb-RZCY816Z3CM-LI9yTM`.

The user requested that connection details be retained for future reconnection. Pairing succeeded using this workstation's existing ADB installation. ADB retains its pairing credentials in the workstation's normal private ADB storage; do not copy them into this repository. The temporary pairing code is deliberately not retained.

## Reconnect

The last working wireless-debugging endpoint was `192.168.29.191:44969`:

```sh
adb devices -l
adb mdns services
adb connect 192.168.29.191:44969
adb devices -l
```

Keep the phone and workstation on the same LAN with wireless debugging enabled. This PC was connected by Ethernet at `192.168.29.164`; the phone was on Wi-Fi. mDNS discovery returned no services even though explicit pairing and connection worked. Do not infer that the phone is unavailable solely from empty mDNS output.

Android can change the IP address or connection port. If reconnect fails, ask for **IP address & port from the main Wireless debugging screen**. The **Pair device with pairing code** dialog has a different, temporary port. Existing pairing normally avoids another pairing code; re-pair only if the phone no longer trusts this workstation.

## Scope

This session's device access was authorized to retrieve a Google Maps link from the phone clipboard for the RideSync import bug. Android's shell clipboard command has no implementation and `dumpsys clipboard` returned no text. The failing link was already present in RideSync's import field, so it was read from that app's UI without changing the clipboard or field. Retaining connection details does not authorize unrelated device inspection or changes. Follow the current task's authorization before interacting with apps or installing builds.
