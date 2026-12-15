# RideSync Test 0.3.3 · 15 December 2026

Source commit `301071c`. Android online debug package `app.ridesync.prototype.trial`, version code 8. APK SHA-256 `df4d13925d7c96f9f3a3c39654208b54765ddf2845738bef5d14c96c8e248dd8` matched the installed Samsung APK. The older app has a different signing key and remains installed.

## Try it while parked

1. Open **RideSync Test** and tap **Connect my bike**. Open phone setup on the dash and select its RE_ network when Android asks. The saved bike disconnects after the pairing check.
2. In Google Maps, share a place with **RideSync Test**. Review the destination. Tap **Check route on phone** to test GPS, routing and background map rendering independently. Stop this check before using the bike. No visible map is expected on the phone.
3. With the bike saved, tap **Navigate on bike**. If asked to use a road endpoint, verify access first. The endpoint may be on a different side of a property. The app requires approval for a final gap over 75 m and up to 500 m. Origins, intermediate stops and automatic reroutes retain the 75 m bound.
4. Check for an actual moving map on the TFT. Lock the phone for at least a minute while parked. If anything fails, tap **Mark issue** or **Diagnostics → Mark issue now**. Save the diagnostic ZIP promptly. The phone records independently of the computer. Reconnect to the same Wi-Fi afterward for retrieval. Leave the app and its data installed.

## Evidence

- 75 host tests passed with no skips. Coverage includes 1,000 mixed short-link attempts, 200 local HTTPS imports, 1,000 strict versus review route comparisons, log rotation and export, and simulated dashboard authentication, projection ordering and recovery. The opt-in live link was the public Victoria Memorial in Kolkata. No public service was stress tested.
- Android 16 emulator. Google Maps search and Share delivered a short link. The original build imported it but rejected the road gap. The updated app requested approval at 189 m. Final build replay of the Android share produced a route and ready map using simulated GPS. Cancelling the Wi-Fi chooser recorded the failed pairing and session end. With the display asleep, 13 samples showed 20 to 258 encoded frames over 60.022 seconds and zero reported drops. No secure keyguard was set. This was local rendering with zero bike packets.
- Five instrumentation tests passed on each of the emulator and Samsung SM-S928B (API 37), including map fixtures through AVC/RTP and decode, diagnostic export and redaction. A real Android SEND intent on the Samsung logged a timeout, secure DNS retry and successful import. The simplified home screen was verified. No live route using the phone's private GPS position was submitted.
- Online release assembly and lint passed. Both lint runs reported 0 errors and 17 warnings. The release artifact is unsigned. This test build uses a trial routing service and best-effort tiles.

## Garage evidence

The recorder stores app-private event metadata and samples. It excludes credentials, URLs, precise coordinates and packet payloads. Look for ui.pair_requested, permission results, wifi.*, auth.*, control.*, projection.*, session.phase, online.*, pipeline.sample, error and session.ended. Retention is limited to eight files of approximately 1 MiB each with pruning after seven days at startup or rotation. Save a ZIP before rotation.

Physical TFT pairing, map visibility, latency, Samsung screen-off navigation, real-world accuracy, cellular coexistence and bike reconnect remain open. See GARAGE-TEST.md for detailed checks.
