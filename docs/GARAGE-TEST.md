# Prototype 1 garage test

Current build: online open-source navigation. Use **RideSync Test** for version 0.3.3 installed alongside the older app. Enable mobile data. See [ONLINE-MAPS.md](ONLINE-MAPS.md) for service limits.

Use a parked motorcycle for initial interaction tests. No firmware, ECU or motorcycle-control operation is performed by this prototype.

## 1. Test the phone recorder and encoder first

Before starting a display session, run the Android share-import checks in [MAPS-IMPORT-FIX.md](MAPS-IMPORT-FIX.md). Confirm the intended destination and every supported intermediate stop. Successful link resolution alone does not verify map or positioning accuracy.

1. Open RideSync Test on Android 12 or newer.
2. Choose **Diagnostics → Test phone encoder**.
3. Check that encoded-frame counters increase. This mode does not show Google maps or send video to a bike.
4. Lock the phone for 60 seconds; unlock and inspect counters. Open Diagnostics and mark an issue if the session stopped or stalled.
5. Stop, save the diagnostic ZIP, and retain it as the baseline.

If this fails, fix phone/encoder/foreground execution before testing the bike. The instrumented tests can additionally be run from Android Studio or `./gradlew -PridesyncSideBySide=true :app:connectedOnlineDebugAndroidTest` with the phone attached. They cover real Android ZIP creation, sensitive-field rejection and EGL/MediaCodec AVC/RTP production. All three passed on a Samsung SM-S928B running Android 17 / API 37. This does not verify the Google renderer, screen-off service continuity or actual TFT reception.

## 2. Test the actual TFT with an independent pattern

1. With the motorcycle parked and ignition on, open the Tripper Dash's phone setup. Royal Enfield documents holding the joystick to the right for about three seconds to display the pairing code. Use Digital mode for full map projection. [Royal Enfield pairing guide](https://www.royalenfield.com/in/en/tripper-dash/)
2. In RideSync, tap **Connect my bike**. Grant precise location and nearby Wi-Fi access if Android requests them. Choose the `RE_…` network that matches your dash in Android's Wi-Fi dialog.
3. Wait for **Saved bike**. Pairing disconnects after authentication. **Navigate on bike** reconnects when you start a route. RideSync remembers the Wi-Fi name only after the dashboard accepts authentication. It uses the documented community factory Wi-Fi profile for discovery. Use **Diagnostics → Manual bike Wi-Fi setup** if the dash uses a different password. Use **Diagnostics → Forget saved bike** to choose another bike. [OpenMotoDash interoperability instructions](https://github.com/OpenMotoDash/better-dash#quick-start)
4. Tap **Diagnostics → Test bike display**. Android may ask to approve Wi-Fi again. Record the visible phone phase and what the TFT displays. Authentication and packet counts cannot confirm display success.
5. If the pattern appears, note the time, lock the phone for 60 seconds, then unlock. Record whether the pattern kept moving, froze, disappeared or displayed native overlays.
6. Stop. Confirm projection ends cleanly. Save the diagnostic ZIP. Repeat after reopening RideSync to verify the saved dash works without re-entering details.

If only loading dots or no image appears, mark the time and export logs. A dash Wi-Fi drop during streaming starts up to three connection attempts. If RideSync reports that it could not reconnect, restart the session when the dash is ready.

## 3. Test online navigation

1. In Google Maps, select a nearby destination, Share, and choose **RideSync Test**. Confirm the destination/coordinates and available stops in text. No map is shown on the phone.
2. Tap **Use destination → Check route on phone** and grant precise location permission. If an alternate road endpoint is offered, check it before accepting. GPS and an internet connection are required. Use a coordinate share if the name-only destination is ambiguous.
3. Stop the phone check, then tap **Navigate on bike**. Confirm that the map covers the whole route, the green destination pin is correct and the selected roads are appropriate/legal for the motorcycle.
4. Observe the actual TFT map, OpenStreetMap attribution and turn readability before testing phone lock.
5. Check that new map tiles load over mobile data while connected to dash Wi-Fi. With the motorcycle parked, interrupt only internet access and verify that the active route still renders with an explicit notice if visible tiles are missing. Restore internet and check that tiles return. Test dash Wi-Fi interruption separately. Save a ZIP for each attempt.

## 4. Test dashboard reconnect

1. Once the TFT is displaying the shared route, park with the ignition on. Record the time, briefly switch the ignition off and back on, and leave the navigation session open. If Android prompts for Wi-Fi approval, record that and approve while parked.
2. Record the time until the map is moving again, any prompt, and whether RideSync kept the same destination and session. **Sending frames** indicates phone-side output. A visible, moving map establishes dashboard recovery.
3. Repeat with the phone locked after the ordinary locked-phone test passes. Record whether recovery happened while it was locked. Save the diagnostic ZIP and a video of the dash if possible.

Do not claim an exact Google Maps customized road route was imported. Supported links supply destinations/waypoints; route computation is independent. A map centered elsewhere is not a reliable destination import, so unsupported links fail visibly.

## Include with each ZIP

- Bike model and exact dashboard firmware version if available.
- Phone model/Android version (also present in metadata).
- Which APK/build and Google/test source were used.
- What appeared on the TFT, approximate duration and the marked issue time.
- Whether phone lock, battery saver, Wi-Fi loss or mobile-data changes were involved.
- Optional photo/video of the TFT. Avoid exposing other people's locations or account details.

Next acceptance gates are sustained animation, moving offline map, lock/unlock continuity, clipping/overlay calibration, operation without mobile internet, recovery and a physical run exceeding two hours. None is claimed as already hardware verified.

## Reliability and accuracy observations

The user will perform physical screen-off, positioning-accuracy, and TFT tests. Record results against the exact APK hash, phone/OS, bike/firmware, and conditions; do not treat host stress tests as physical results.

- **Position and destination:** use several known locations, verify the intended pin and approach road, then compare the displayed position against visible landmarks. Record wrong-road placement, stale position, GPS loss, and incorrect destination/waypoint selection as failures. One correct result does not establish 100% real-world accuracy.
- **Display freshness:** with the motorcycle parked, record a video showing phone lock/unlock or another visible timing reference together with the TFT. Note the longest observed freeze, delayed turn, blank frame, or jump. Diagnostic frame counters measure phone encoding, not when a dashboard actually presents a frame; they cannot independently establish end-to-end latency.
- **Continuity:** progress from 60 seconds locked to 10 minutes, then a sustained run exceeding two hours. Include the battery/power-saver settings and thermal conditions. Confirm the TFT continues updating throughout, not just that counters resume after unlocking.
- **Failure and recovery:** test loss and restoration of internet separately from loss and restoration of dashboard Wi-Fi. Record the visible failure, recovery time and any actions needed. Dashboard retries use 2, 4 and 8 seconds of backoff, plus Wi-Fi and authentication time. Local fixtures verify the retry and control-socket behavior. The actual TFT and Android Wi-Fi approval remain physical checks.
- **Evidence:** mark each issue and export the diagnostic ZIP after the session. Include the video/notes needed to distinguish a current encoded frame from a current, accurate TFT image.

These are release gates, not guarantees of uninterrupted service or zero latency. Do not call a build ready for remote navigation while its physical gates remain unverified or a test has failed.
