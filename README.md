# RideSync

Native Android controls-only navigation projected to a Tripper TFT. The current default uses online OpenStreetMap tiles and Valhalla motorcycle routing. It requires internet access for new routes, new map tiles and rerouting. No regional map import, Google mapping key, billing account or paid routing API is required for the private trial.

The app imports supported Google Maps/geo destinations, tracks the active route on the phone, renders map frames inside a foreground service, and feeds the AVC/RTP dashboard transport. It includes an independent test pattern and an on-phone diagnostic recorder/export. Physical TFT compatibility remains unverified.

- [Current goal and requirements](docs/GOAL.md)
- [Online maps, routing and service limits](docs/ONLINE-MAPS.md)
- [Parked TFT, accuracy and screen-off tests](docs/GARAGE-TEST.md)
- [Diagnostic recorder](docs/DIAGNOSTICS.md)
- [Validation and release history](docs/PROGRESS.md)
- [Official-app evidence and remaining reliability gates](docs/RELIABILITY.md)
- [Saved development-phone reconnection](docs/PHONE-CONNECTION.md)

## RideSync Test on Windows

To keep a previous build installed, run the following from `android-app` with a Windows Android SDK and JDK 17. The test package has its own pairing and logs. Use the same local debug key for subsequent updates. Never commit the key.

```powershell
.\gradlew.bat -PridesyncSideBySide=true :app:assembleOnlineDebug :app:assembleOnlineDebugAndroidTest :app:testOnlineDebugUnitTest :core:testDebugUnitTest :app:lintOnlineDebug
```

See [0.3.3 acceptance checks](docs/TEST-0.3.3.md) and the [garage procedure](docs/GARAGE-TEST.md).

## Build

Android 12 / API 31 minimum; target 36, compile SDK 37.0. This workspace's pinned toolchain uses JDK 21, Gradle 9.6.0 and AGP 9.4.1.

```sh
python3 ridesync/tools/build.py
```

This runs core and app unit and integration tests, online/demo APK builds and lint. Stress tests use controlled local fixtures. The separate routing-fixtures module is test-only.

Standard Gradle entry point:

```sh
cd ridesync/android-app
./gradlew :core:testDebugUnitTest :app:testDemoDebugUnitTest \
  :app:testOfflineDebugUnitTest :app:testOnlineDebugUnitTest \
  :app:assembleDemoDebug :app:assembleOnlineDebug :app:lintDemoDebug :app:lintOnlineDebug
```

Install the signed [ridesync-online.apk](artifacts/ridesync-online.apk) for navigation and the independent test pattern. The build output is `app/build/outputs/apk/online/debug/app-online-debug.apk`. The build hash and validation are in [artifacts/manifest-online.json](artifacts/manifest-online.json).

## Before use

Enable mobile data and pair the dash once from **Tripper TFT → Pair dash**. Choose your bike in Android's Wi-Fi dialog. Share a destination from Google Maps and review the destination and stops before starting navigation. See the [parked test procedure](docs/GARAGE-TEST.md).

Review the destination and stops. Shared destinations and waypoints are routed independently of Google's chosen roads. Real TFT reception, phone-lock continuity, accuracy, displayed latency, calibration and sustained operation remain physical acceptance gates. After losing dash Wi-Fi, RideSync keeps navigation running while it attempts to restore projection. If the attempts are exhausted, restart the session after the dash is ready.

Older Google-key and offline-map instructions describe superseded builds. Recovered application behavior informs the independent TFT implementation. Android Auto emulation, firmware changes, ECU/vehicle control and group backends remain outside scope.
