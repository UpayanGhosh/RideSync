# Screen lock test · 2026-12-15

On the SM-S928B with Android API 37, RideSync Test 0.3.5 ran the local moving pattern in a foreground service. A power key event put the phone into doze. All 15 samples showed locked=true and interactive=false. Between session_ms 15029 and 85133 the frame counter increased from 59 to 332, with zero recorded drops. The service stopped cleanly while locked. The simulator sends no video to a bike. Live maps, screen-off Wi-Fi projection, latency and recovery on the Guerrilla 450 remain unverified.

The installed Royal Enfield 10.1.28(15) base APK SHA-256 was E342D37A83053729404B33061B9D6265710AD7909DEE628E9E7753CAA40121A3. Static inspection of NavigationFragment in classes10.dex showed onStop calling F9 (Handler.removeCallbacks) and L9 with the previously identified projection-disable command. This is method evidence, not a live packet trace. The app also calls Navigator.startGuidance. No official APK was modified.

RideSync 0.3.4 phone logs showed a system DNS connection timeout after 4.29 s, successful secure DNS retry, GPS acquisition after 5.3 s and address rejection after 260 ms before any routing request. The original record lacks a match count. Version 0.3.5 prefers secure DNS for Maps links, overlaps location and address lookup, records result counts and asks before using ambiguous or simplified matches. The exact private share was not replayed. Public landmark emulator validation reached route, GPS and map ready after accepting a 189 m road approach. Host tests 79 passed, Android emulator tests 5 passed, lint 0 errors and 17 warnings.

Installed trial APK SHA-256 A8760149F01A4BD00A1728251B9C8E880530A507DFA551162F72FA3CCE902901

## 0.4.0 live navigation · 2026-12-15

The phone displays the active OpenStreetMap route from the service with its own zoom and viewport. On activity pause the phone viewport releases tile resources. Service-owned GPS and the 526 × 300 encoder run independently. Caption widths use a centered circle with an 8 pixel inset. Validate actual crop and overlays on a parked Guerrilla 450.

The emulator displayed a live Kolkata motorcycle route and maneuver guidance with simulated GPS. After zoom and screen off, the encoder advanced from 99 to 277 frames in 45 seconds of non-interactive samples with zero reported drops. No secure keyguard was configured on this emulator. The phone view returned after waking. 81 host tests passed including 30,000 viewport updates and circular caption checks. Instrumentation passed on both emulator and S24 Ultra (5 each). Lint reported 0 errors and 17 warnings. Physical TFT reception, actual crop and secure-lock projection to the bike are unverified.

Installed RideSync Test SHA-256 B9137B2ED548D1E5FC6406E79D56755FC5105DF92C86A0A24C33DBC76E79A023
