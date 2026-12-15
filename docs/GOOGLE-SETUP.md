# Enable real Google navigation in RideSync

**Historical instructions for the superseded Google prototype.** The current default uses open-source offline navigation with no Google key/billing requirement. Follow [OPEN-MAPS.md](OPEN-MAPS.md) instead.

The current Google APK has no configured API key, so Google navigation is intentionally disabled. The demo APK can test link import, encoding and the independent display pattern; it cannot provide a live Google map.

## 1. Create your Google Cloud configuration

1. Sign in to your own [Google Cloud Console](https://console.cloud.google.com/) and create or select a project.
2. Follow Google's [Navigation SDK account, billing and enablement steps](https://developers.google.com/maps/documentation/navigation/android-sdk/get-api-key). Review applicable charges before enabling billing. Enable **Navigation SDK for Android** for that project.
3. Create an API key in the project's credentials page.
4. Set its application restriction to **Android apps**. Add this build's package and certificate fingerprint:

   | Field | Value for the current Google debug build |
   | --- | --- |
   | Package name | `app.ridesync.prototype` |
   | SHA-1 signing certificate | `0A:FF:85:29:08:CA:4A:54:68:ED:EC:47:74:87:1B:53:FE:1B:FB:5A` |

5. Restrict the key to the Navigation SDK API required by this build. Follow Google's [API key restriction guidance](https://developers.google.com/maps/api-security-best-practices). Save the changes and allow time for propagation.

The fingerprint above was read from this workspace's signed Google APK on 2026-10-25. A different workstation/debug signing key or future release signature requires its own correct fingerprint. The demo package has a different application ID and is not the build to configure for Google navigation.

## 2. Store the key locally

Edit `ridesync/android-app/local.properties`, preserving its existing `sdk.dir` line. Add:

```properties
GOOGLE_MAPS_API_KEY=YOUR_RESTRICTED_ANDROID_KEY
```

Replace the placeholder with the actual key. Keep this file private and out of source control. Do not paste the key into chat, screenshots, exported logs or a shared document. If the key is stored in another local file, give the agent only that file's path so it can configure the build without displaying the value.

## 3. Build the configured APK

From `/var/home/Shorty/Desktop/RE`:

```sh
python3 ridesync/tools/build.py :app:assembleGoogleDebug :app:lintGoogleDebug
```

Use the resulting `ridesync/android-app/app/build/outputs/apk/google/debug/app-google-debug.apk`. The existing convenience copy named `ridesync-p1-google-unconfigured.apk` remains unconfigured until a new configured build is deliberately packaged. Do not assume that editing the local file changes an APK already installed on the phone.

The configured Google app appears separately from the demo package. Its **Google navigation** option should become available. Accept Google's SDK terms when requested and grant the app's contextual location permissions. Verify an intended nearby destination before testing dashboard output.

## 4. Verify before the garage/ride tests

Follow [GARAGE-TEST.md](GARAGE-TEST.md), beginning with local rendering and the parked TFT. A configured key only removes the configuration gate; it does not prove working screen-off rendering, dashboard compatibility, location accuracy, or recovery.

If Google navigation remains unavailable, confirm that the rebuilt Google package was installed and that `GOOGLE_MAPS_API_KEY` is nonempty in the local build file. If route preparation fails, verify the project's SDK/billing configuration, the Android package restriction, the APK's actual signing fingerprint, internet access and terms acceptance. Do not solve a restriction error by leaving the key unrestricted.

The Navigation SDK provides the map layer used here; do not add the separate Maps SDK dependency to this app. Google's [setup requirements](https://developers.google.com/maps/documentation/navigation/android-sdk/setup-overview) explain this integration requirement.
