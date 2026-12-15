# Google Maps projection

The `gmaps` flavor is an experimental Android 14+ build, installed separately as `app.ridesync.prototype.gmaps` (RideSync Maps). It projects the installed Google Maps app; it does **not** use the Google Maps SDK or require a Google Maps API key. Maps itself and Shizuku are separate applications with their own requirements. Bike firmware, Android vendor restrictions, screen behavior, and navigation notification formats can affect compatibility.

## Setup and ride

1. Install Google Maps and [Shizuku](https://shizuku.rikka.app/). Start Shizuku using its instructions, then grant RideSync Maps access in the pre-ride checklist. Shizuku's wireless-debugging service may need restarting after a reboot.
2. Enable Wi-Fi, location and nearby-device access when prompted. Allow unrestricted battery operation if appropriate for your device. If Adaptive Connectivity disrupts the bike connection, disable it in phone settings.
3. Park the bike, open its phone setup, and pair its dashboard Wi-Fi through RideSync. Start Google Maps on the phone and start a navigation route. In RideSync Maps, choose **Start Google Maps on bike**. The checklist can also open Maps on the phone if Shizuku is unavailable.
4. Use **Stop** in RideSync to end the session. Maps navigation is not force-stopped; check Maps separately if you want to end the route.

## How it works and privacy

A Shizuku user service creates a virtual display for the Maps task. RideSync captures that display through an `ImageReader`, composites a circular crop and navigation overlays on the encoder surface, and streams H.264 and dashboard control packets over the bike's Wi-Fi. Navigation state is read from Maps notifications. This relies on Android and Maps behavior outside RideSync's control; other applications or system dialogs should not be assumed safe to project.

Shizuku grants privileged system access: the helper can read notification information, move the Maps task, and control the phone panel. Caller and media sharing are separate, default-off opt-ins in the checklist; caller names may also need contacts permission. Only enable these if you want that information on the dash.

**Power button compatibility** is off by default. When enabled, it attempts to keep Android awake behind the secure lock screen while blanking the panel. It does not remove the lock. The panel-control APIs are device dependent and can fail; validate on your phone while parked. Stopping the session attempts to restore the panel and return Maps to the primary display. If a failure leaves the panel dark or Maps displaced, wake/unlock the phone and reopen Maps; restart Shizuku or the phone if necessary. Do not rely on this mode until tested on your device.

## Build and validation

From this directory, with an installed Android SDK and JDK 17:

```powershell
.\gradlew.bat :core:test :app:testGmapsDebugUnitTest
.\gradlew.bat :app:assembleGmapsDebug
```

The debug APK is under `app/build/outputs/apk/gmaps/debug/`. These commands are validation steps, not a claim that a particular checkout or device has passed them.

For loopback, run [dash-nav](https://github.com/hateme-loveme-idc/dash-nav)'s `vdash` on the Android device or emulator so it listens at `127.0.0.1` control port `2100` and video port `5100`; a server on a separate computer is not automatically localhost on Android. Use RideSync **Diagnostics** to send a test pattern or Google Maps to vdash. The phone encoder test uses a local test pattern and does not require Shizuku. Follow upstream `vdash` instructions for its receiver and `cluster.py` viewer. Verify handshake, moving video, crop, overlay readability, and recovery; loopback does not prove real-bike behavior.

For a physical bench test, park safely and connect the intended bike. Check that the dash exits loading, the arrow and turn/ETA overlays are readable, and the display continues updating during a route. Test joystick actions, optional caller/media sharing, disconnect and reconnect, stopping, and panel restoration. Test secure-lock compatibility only after checking normal operation, and confirm the phone can be recovered. Capture the diagnostic ZIP after marking any issue. GPS accuracy, latency, screen-off continuity, and TFT compatibility require separate real-device checks; no result is implied here.
