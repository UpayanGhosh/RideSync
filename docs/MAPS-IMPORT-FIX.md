# Google Maps share import fix — 2026-10-25

## Reproduced failure

RideSync's existing import field contained the failing `maps.app.goo.gl` link and the reported resolution error. The link was read from RideSync's UI after the user authorized retrieval from the phone. No clipboard text was changed. To avoid retaining the destination here, the exact tested link is identified by SHA-256 `8f1bd0739528d0af8f729f236d2c70f6caf22a90be71ee2f491865430f973695`.

The local network's DNS returned `49.44.79.236` and `2405:200:1607:2820:41::36` for `maps.app.goo.gl`. An IPv4 connection to the returned address timed out after 4,002 ms. Google Public DNS returned Google addresses, including `142.250.29.138`. Connecting to that address while preserving the original HTTPS hostname, SNI, and certificate verification returned HTTP 302 to a supported Google Maps place URL. These observations identify a DNS/connectivity failure on the tested network; they do not establish why its DNS returned those addresses.

The original resolver collapsed this network failure into “Could not resolve this Google Maps short link. Share a full directions link or enter coordinates.” Asking the user to change the shared link did not address this failure.

## Change

`ShortLinkResolver` first uses normal system DNS. After an I/O failure it retries the same HTTPS request using Google DNS over HTTPS through OkHttp's official `okhttp-dnsoverhttps` module. Normal certificate and hostname validation remain enabled. Automatic HTTP redirects remain disabled so every next target passes the existing host/scheme/port/user-info checks before another request. The resolver accepts at most five redirect responses, bounds each Location value to 16,384 characters, and closes each response. Coroutine cancellation propagates. If both network attempts fail, the message now identifies an internet/reachability problem.

This changes application networking only. The phone's DNS settings, router, clipboard, and stored destination were not modified. DNS queries to `dns.google` contain the short-link hostname; the link itself is requested from the original Google host. No Google API key is needed for link expansion. A configured Navigation SDK key remains necessary for actual Google navigation.

Version: `0.1.1-prototype`, versionCode `2`. The same fix is compiled into the demo and Google APKs. The demo can import links and exercise a test display; it does not render a live Google map.

## Validation

- The original timeout behavior was captured by a failing regression before the fix: `.cache/logs/run-lw1fdjuq.log`.
- Unit cases cover successful destinations/waypoints, timeout and DNS retry, offline errors, cancellation, relative redirects, unsafe targets, oversized headers, five-hop success, and redirect loops.
- Controlled local HTTPS integration covers a redirect chain, request headers, DNS-failure fallback, disallowed redirect rejection, a missing Location header, and certificate hostname mismatch.
- Local HTTPS stress: 200 imports at maximum concurrency 8, with destinations and intermediate stops checked for every result.
- Resolver stress: 1,000 imports at maximum concurrency 8, with unique destinations, recoverable timeouts, and persistent network failures checked independently.
- An opt-in live integration check successfully resolves the exact failing link. An earlier instrumented host run observed the normal transport timing out and the secure-DNS retry succeeding. Public Google servers were not stress tested.

The final build/test/lint evidence and APK hashes are recorded in `../artifacts/manifest.json`. The optional live test requires `RIDESYNC_LIVE_MAPS_LINK` in the build environment; otherwise it is explicitly skipped. Use a non-sensitive test link and rerun the test task when changing only that environment variable, because Gradle does not treat it as a declared incremental input.

The live test runs under Robolectric with OkHttp's Android resources initialized. The real APK includes OkHttp's AndroidX Startup initializer in its merged manifest. This is host validation, not a claim that the new APK was installed or tested on the phone.

## User verification

1. Install the updated demo APK. Share the same Google Maps link to RideSync through Android's share menu.
2. Check the displayed destination and stop count before confirming. Repeat once with RideSync already open and once after closing it.
3. Check a normal full directions link and a shared route with an intermediate stop. Confirm each intended destination/stop, not merely the absence of an error.
4. With internet unavailable, confirm a clear failure. Restore internet and retry the same link; confirm recovery.

Offline/expired links can still fail. Route import supplies destinations and supported waypoints; RideSync independently recalculates the road route. Link resolution does not establish positioning accuracy, Google renderer behavior, screen-off continuity, TFT reception, or latency. Follow `GARAGE-TEST.md` for those separate physical gates.
