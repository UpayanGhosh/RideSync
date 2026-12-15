# RideSync goal

Updated by user request on 2026-11-18.

Build a fully functional, reliable single-rider Android navigation application that renders current maps on the Tripper TFT while the phone screen is off, with accurate destination/position handling and low, measured end-to-end display latency.

## Open-source requirement

Navigation must accept a destination wherever the rider wants to go and must work without manually importing a regional map or routing files. The online default uses OpenStreetMap tiles and a Valhalla motorcycle route. The phone retains the active route in memory and labels unavailable map tiles and rerouting failures. The previous offline build is a legacy development variant.

Replace the Google Navigation SDK dependency with an open-source map/navigation stack using OpenStreetMap-compatible data. Ordinary navigation must not require a Google API key, Google Cloud billing account, or a paid mapping/routing API. Continue accepting supported Google Maps shared links as destination/waypoint inputs where possible; rendering and route calculation must be independent of Google.

Open-source licensing does not make public infrastructure unlimited or guarantee free hosting. Use data sources whose terms permit the intended use. The default public Valhalla server is a limited private-rider trial dependency. A production deployment needs a suitable Valhalla instance. Document internet and service requirements. Fetch only displayed community tiles and follow the tile usage policy.

## Reliability and verification

- Let the rider select their dash through Android's Wi-Fi picker, authenticate it, and reuse the verified selection for later rides. Verify first pairing and repeat connection on the user's Guerrilla 450 before claiming seamless connectivity.
- Require meaningful unit, integration and stress tests for every developed feature.
- Preserve controls-only phone UI, service-owned rendering, the existing encoder/TFT transport and on-phone diagnostic export.
- Handle stale/ambiguous locations, wrong destinations, route deviation, network failure and recovery explicitly. Do not invent positions or pretend stale data is current.
- Measure actual displayed latency and verify screen-off continuity, sustained operation, accuracy and reconnect behavior on the user's phone and Tripper TFT.
- Use recovered official RE protocol/lifecycle evidence as a reference without copying proprietary implementation or claiming reliability parity from static analysis.
- The user will perform physical screen-off, accuracy and TFT tests; preserve their evidence and exact APK/build identity.
- Treat 100% accuracy, uninterrupted service and zero latency as aspirations that cannot be guaranteed. Completion requires documented, meaningful acceptance results and disclosure of remaining limits.

The previous requirement to configure a Google Navigation SDK key is superseded for the new default implementation. Existing Google-specific setup documents describe the older optional prototype and are not prerequisites for the open-source build.
