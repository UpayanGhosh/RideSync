# Prototype 1 progress — 2026-10-22

## Update — 2026-10-25, version 0.2.0-offline-prototype

The default is now open-source offline navigation: Mapsforge 0.25.0 plus pinned MIT BRouter source and local OpenStreetMap regional data. Google SDK/key/billing requirements are removed. [GOAL.md](GOAL.md) records the updated objective; [OPEN-MAPS.md](OPEN-MAPS.md) has cost/data/setup details. Install `../artifacts/ridesync-offline.apk`; current exact hashes are in the manifest. The previous Google APK is archived under artifacts/legacy.

Implemented local routing/maneuvers, direct service-owned Canvas maps, fixed TFT scale, private atomic data imports, GPS quality/progress/original-destination checks and local off-route recalculation. Regional .map/.rd5 files must be imported before use. Coordinate navigation needs no online router; names and short-link inputs can need internet during preparation. Dashboard Wi-Fi reconnection remains manual.

Final log `.cache/logs/run-9e8xvyoj.log`: **91 passing host test executions, 59 distinct tests** across core/demo/offline; no skipped/failing tests. Both APKs build and signatures verify. Lint has zero errors (13/14 warnings). Added real-road routing, deterministic routing stress, 3,001 progress fixes, atomic import stress, native map-frame stress, phone-density independence, GPS timeout/quality, original-destination arrival and reroute-failure coverage. APK inspection confirms Google Navigation SDK/key metadata and test datasets are absent.

Neither new APK was installed or physically tested. The user will verify actual accuracy, phone-lock continuity, visible TFT output, attribution/clipping, latency, endurance and recovery. Host stress is not physical acceptance or reliability parity.

## Update — 2026-10-25, version 0.1.2-prototype

Projection startup now sends readiness before projection enable and route metadata, matching the recovered u6/u7 paths. Partial-start failure cleanup attempts stop/disable. Four local UDP/unit/fault/stress tests were added; 39 host tests pass, including 300 starts / 1,500 datagrams with sequence wrap. Both APKs build, both packaged signatures verify, and lint has zero errors (13/14 warnings). Current hashes and complete validation metadata are in `../artifacts/manifest.json`; final log `.cache/logs/run-010wnlej.log`. See [TFT-STARTUP-TRACE.md](TFT-STARTUP-TRACE.md).

No new build was installed on the phone or tested on a TFT. Google key setup, screen-off maps, actual accuracy, latency and recovery remain open gates. The source-free REA index now contains 114 records / 97 selected method bodies; this does not establish complete protocol coverage or official-app reliability parity.

## Update — 2026-10-25, version 0.1.1-prototype

Updated APKs are packaged with current hashes in `../artifacts/manifest.json`. Fixed the reproduced Google Maps short-link DNS/connectivity failure with an HTTPS DNS retry, and removed an unconditional two-hour healthy-session shutdown. Thirty-five host tests pass, including the exact live link, HTTPS integration, 200 concurrent HTTPS imports (maximum 8), 1,000 mixed fault/retry imports (maximum 8), and eight simulated hours of service maintenance. Both APKs build and signatures verify; lint has zero errors (demo 13 warnings, Google 14). Final log: `.cache/logs/run-m08i_hd3.log`.

The new demo APK is 31,258,095 bytes and the Google APK is 102,103,296 bytes. Neither new APK was installed or tested on the phone. Physical test results below are historical. Google remains unconfigured; see [GOOGLE-SETUP.md](GOOGLE-SETUP.md). Physical screen-off, accuracy and TFT tests will be performed by the user. See [MAPS-IMPORT-FIX.md](MAPS-IMPORT-FIX.md) and [RELIABILITY.md](RELIABILITY.md) for validation scope and remaining compatibility/recovery gates. No official-app reliability parity is claimed.

## Initial delivery (historical)

## Delivered

- Native Kotlin/Compose project with separate `core`/`app` modules and demo/Google flavors.
- Clean phone controls, contextual permissions, destination confirmation, share-menu/geo handling and supported shortened Maps link resolution. No phone map screen.
- Independent animated test scene and experimental Google virtual-display renderer.
- User-started foreground session, single-threaded EGL encoder, latest-frame buffering, AVC normalization and RTP packetizer.
- Experimental network-bound Tripper Wi-Fi/session/projection adapter with finite auth retries, reduced route metadata, stop controls and diagnostic evidence. It is not a verified complete TFT client.
- On-phone recorder, manual/notification issue markers, local ZIP save/share, APK/member hashes, privacy exclusions and bounded retention.
- PC bundle verifier and readable garage-test instructions.

Artifacts are in `../artifacts/` with hashes and validation metadata in `manifest.json`:

- `ridesync-p1-display-test.apk`: credential-free demo/test build, approximately 45.9 MiB.
- `ridesync-p1-google-unconfigured.apk`: compiled Google SDK build, approximately 100.9 MiB. Google navigation intentionally remains disabled until a restricted SDK key is supplied and the app rebuilt.

These are debug APKs. No production key/signing credential is included.

## Checks passed

| Check | Result |
| --- | --- |
| Core Kotlin tests | 11 passed: Maps URLs/place/geo imports, destination ambiguity/spoof rejection, K1G vectors/malformed frames, synthetic RSA round trip/fresh key, AVC normalization and RTP fragmentation/timestamps/sequence wrap |
| Robolectric recorder tests | 3 passed: correlated session/issue/error export, message/field privacy, ZIP hashes and bounded rotation |
| Existing Python research/context tests | 10 passed |
| Demo and Google debug APKs | Built successfully |
| Instrumentation APK | All three tests passed on Samsung SM-S928B, Android 17 / API 37 |
| Lint | Zero errors; demo 13 warnings, Google 14 warnings |
| APK signatures | Both verify under APK Signature Scheme v2 with one debug signer |
| Standard Gradle wrapper | Distribution checksum enforced; wrapper `help` succeeded |
| Isolated build helper | Full build/tests/lint succeeded |
| Export interoperability | Python verifier accepted the Android-code-generated Robolectric ZIP and correlated its session/issue/error |
| Corruption detection | Changing `device.json` without updating its hash was rejected |

Remaining lint warnings concern synchronous preference commits (intentional session-exit durability), safe inlined permission-name constants on older APIs, optional KTX/style replacements, the selected target/Gradle compatibility baseline and newer minor dependencies. No lint baseline or blanket error suppression is used.

Physical-device instrumentation log: `.cache/prototype/device-tests.log`. Home-screen evidence: `.cache/prototype/phone-home.png` and `phone-ui.xml` (RideSync only). Google flavor was rebuilt after removing unused SDK-declared background-location, shared-storage, Bluetooth and boot permissions; build/lint log `.cache/logs/run-7ljp0cgs.log`.

Latest full build log: `.cache/logs/run-46m0j_4m.log` at repository root. Python test log: `.cache/logs/run-cmrtftnt.log`. Android test/lint reports remain under module `build/` directories; delivery manifest records the APK SHA-256 values. Generated logs/builds are local ignored artifacts.

## Simulated and unverified

- **Simulated:** test roads, movement and synthetic crypto/packet fixtures; Robolectric Android environment.
- **Phone verified:** demo APK installed; three instrumentation tests passed (real EGL/MediaCodec AVC/RTP production, ZIP/hash creation and sensitive-field rejection). Activity launch and the home layout were inspected on Samsung SM-S928B, Android 17 / API 37.
- **Not device verified:** foreground-service session continuity, Google navigation/virtual-display pixels, lock/unlock, actual GPS quality, Wi-Fi/cellular coexistence and FileProvider/document-picker interaction.
- **TFT hardware verified:** none. No motorcycle connection or video reception test was performed.
- **Phone interaction stopped:** the user asked to use the phone normally. No screen-lock test was run; continue only independent PC work unless further device testing is authorized.
- **Emulator:** installed Android Emulator 37.2.12 and API 36 Google APIs image. It crashes during boot on this Linux host; attempted software graphics, disabled Vulkan, offscreen window, CPU-only and GPU-off variants did not establish a usable test device. Logs are retained under `.cache/prototype/emulator*.log`. Those emulator failures remain recorded; subsequent physical-phone tests supersede the instrumentation blocker, without establishing TFT or screen-off success.
- **Google credentials:** none configured. A compiled dependency and source adapter do not establish working Google map output.

## Current technical gates

1. Install the demo APK on a real Android 12+ handset; run local test and instrumentation checks. Verify recorder export before the garage session.
2. Test the pattern on the parked TFT. The reduced startup/route metadata may be insufficient; authentication/packets sent must not be confused with display success. Refine only from captured evidence.
3. Configure a restricted Google Navigation SDK key and appropriate billing/terms. Check two-wheeler routing support and map/display attribution requirements.
4. Prove the service-owned Google renderer produces live pixels while locked, with concurrent mobile internet and clean resource release.
5. Calibrate circle/safe area/native overlays. Verify firmware-specific startup/heartbeat obligations and decoder parameter-set/reconnect behavior.
6. Test sustained thermal/battery behavior. Reconnection is currently explicit; no automatic session recovery is claimed.

The app is a buildable, testable experimental foundation. It is not yet a hardware-proven Google Maps-on-Tripper release. Group backend, SOS, GPX, full offline navigation and Android Auto emulation remain outside Prototype 1.

## Next test

Follow [GARAGE-TEST.md](GARAGE-TEST.md), beginning with **Local test + Test pattern**. Export a ZIP after each attempt. The installed APK hash in the bundle should match `artifacts/manifest.json` before attributing failures to this source revision.
