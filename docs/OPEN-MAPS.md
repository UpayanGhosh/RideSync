# Open-source offline navigation

These instructions are for the legacy `0.2.0-offline-prototype` variant. The current app uses [online navigation](ONLINE-MAPS.md) without regional imports. The saved product objective is [GOAL.md](GOAL.md).

## Cost and components

Google's Navigation SDK requires a billing-enabled project, although it has a monthly no-cost allowance. See [Google's pricing explanation](https://mapsplatform.google.com/resources/blog/making-navigation-sdks-more-accessible-with-new-pricing/) and [SDK billing documentation](https://developers.google.com/maps/documentation/navigation/android-sdk/pricing).

RideSync now renders local OpenStreetMap vector maps with **Mapsforge 0.25.0** and computes routes on the phone with **BRouter**. Ordinary coordinate-based navigation needs no mapping API key, paid routing service, subscription, Google Play services, or server you must host. Regional data is downloaded separately. Normal mobile-data/storage costs can still apply when obtaining those files.

The application draws OSM attribution on navigation frames. Mapsforge's LGPL texts/notice and BRouter's MIT licence are bundled in the APK. The BRouter source revision is pinned in `android-app/brouter/UPSTREAM.md`. The routing profile retains BRouter's motor-vehicle weighting and uses motorcycle access tags. Live traffic is unavailable; OSM road/access data and GPS quality still limit real-world accuracy.

## Download regional data before your ride

1. Obtain **one uncompressed Mapsforge `.map` file covering the entire planned route** from the [Mapsforge download catalogue](https://download.mapsforge.org/maps/v5/) or a compatible provider listed by the project. Extract `.zip`/`.gz` archives first. [Mapsforge](https://github.com/mapsforge/mapsforge) documents the format and offline maps.
2. Obtain the corresponding complete **BRouter `.rd5` routing segments** from the [official segments directory](https://brouter.de/brouter/segments4/). [BRouter's documentation](https://github.com/abrensch/brouter#get-the-required-segments-data-files) explains the 5°×5° naming: for example `E85_N20.rd5` covers longitude 85–90°E and latitude 20–25°N. Download every region needed by the route and reasonable detours. Use full `.rd5` files, not incremental patch files.
3. Install `ridesync/artifacts/ridesync-offline.apk` on the Android phone. The package is `app.ridesync.prototype`; the separate demo package remains available for the test pattern.
4. In RideSync, choose **Import offline map / routing files** and select the `.map` and `.rd5` files. More than one `.map` in a selection is rejected. Each valid file is copied into the app's private storage and atomically replaces its previous version. Keep enough free space for a temporary copy; individual files are limited to 4 GiB. Earlier valid imports remain if a later selected file fails.
5. Check that the UI reports a map and the required routing regions. The map must cover every stop and the entire calculated route. No map/routing data is bundled for your region automatically.

Data hosts provide files intended for offline use; the app does not bulk-download community raster tile servers. Keep the data up to date and obtain it over a trusted connection. Import format/coverage checks do not certify that road data is current or correct.

## Start navigation

1. Share a supported Google Maps destination/route to RideSync, or paste a `geo:LATITUDE,LONGITUDE` link. Review and confirm the intended destination and intermediate stops.
2. Coordinate inputs work without internet once regional data is installed. A name-only link needs the phone's optional address lookup service during preparation; that service may require internet. If it is unavailable or ambiguous, share coordinates instead. Short-link expansion also needs internet when the link has not already been expanded.
3. Choose **Offline navigation**, grant precise location permission, and wait for a fresh GPS fix. A failed/expired GPS request returns an error rather than leaving preparation running forever.
4. Use **Local test** first, then the parked **Tripper TFT** procedure in [GARAGE-TEST.md](GARAGE-TEST.md). The phone stays controls-only; the map is rendered by the foreground service.

The map follows actual GPS coordinates, with the planned route and a separate green destination marker. It is north-up. Turn instructions come from BRouter. Poor/stale GPS is labeled and does not advance trusted progress. Stops snapping more than 75 m to a routable road are rejected. "Destination nearby" uses the original destination coordinate, not merely a snapped road endpoint; a remaining approach is shown explicitly. These filters are not a guarantee of physical accuracy.

After three good off-route fixes, local recalculation is attempted with a 30-second cooldown, retaining unvisited stops. Failed recalculation remains visible. Leaving the imported map coverage is reported. Routing/map rendering continue without an internet connection; dashboard Wi-Fi loss still ends the projection session and requires a manual restart.

## Validation and remaining gates

Automated checks cover real-engine routes/maneuvers against a locally generated OSM graph, deterministic repeated routing, GPS quality/progress/destination semantics, file import/failure/atomic replacement, native host map rendering, fixed TFT pixel scale on a high-density phone configuration, frame scheduling/cleanup, GPS timeout and local-reroute failure. Existing protocol, import, crypto, recorder, lifetime, HTTPS and UDP tests remain in the build. Exact suite counts, stress parameters, APK hashes and logs are in `../artifacts/manifest.json`.

The tiny upstream map and road graph are test fixtures, not navigation data for your region. Host rendering output is `android-app/app/build/verification/offline-map.png`. It is not evidence that the TFT displayed an image.

The new build has not been installed or tested physically by the agent. The user will test actual destination/road accuracy, screen-off continuity, displayed latency, sustained operation and recovery. Firmware startup compatibility, clipping/attribution visibility and automatic dashboard reconnection remain open. No 100% real-world accuracy, zero-lag, uninterrupted-operation or official-app-parity claim is made.
