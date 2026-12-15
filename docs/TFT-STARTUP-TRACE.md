# Focused TFT rendering/startup trace — 2026-10-25

## Control-path follow-up and version 0.1.2

Three additional complete method reads (`nav-k9`, `nav-u6`, `nav-u7`) bring the retained source-free index to 114 records / 97 method bodies. Evidence log: `.cache/logs/run-9xamd__5.log`.

`u6` and `u7` conditionally forward frame-ready `05/56:55` before projection-enable `06/05:55`. `u7` subsequently invokes the route/context metadata sender. `k9` submits a bitmap to the encoder, then conditionally sends frame-ready; it can also schedule a further readiness callback after 1,600 ms. These are selected static paths with state-dependent behavior, not a universal firmware contract or acknowledgement specification.

RideSync's previous startup sent its route-card projection-enable flag and explicit projection-enable before frame-ready. Version `0.1.2-prototype` (versionCode 3) keeps its existing hostname/context prefix, then sends frame-ready, projection-enable and route metadata in the observed order. It marks projection as attempted before the readiness/enable pair, so `close()` attempts stop/disable after a partial startup failure. No manufacturer method implementation was copied.

Validation exercises the actual `DashboardSession` control sends against a local UDP receiver under Robolectric. Four tests cover independent observed wire vectors, startup/stop ordering (including flags inside route metadata), a simulated enable-send failure and cleanup, and 300 repeated starts / 1,500 local UDP datagrams with sequence wrap. Android network binding is shadowed; this does not establish routing or acceptance on a physical TFT. Ordering regressions failed before the fix (`.cache/logs/run-3y84d3m_.log`). The final full build passed 39 host tests, both APK builds and lint with zero errors (`.cache/logs/run-010wnlej.log`). Both packaged APK signatures verify; current hashes are in `../artifacts/manifest.json`.

No new APK was installed on the phone. Actual accepted startup, visible TFT output, recovery, screen-off behavior, accuracy and latency remain physical gates. Google key configuration remains pending. Further broad decompilation is not a substitute for the user's parked TFT export.

## Earlier snapshot-scheduler trace (evidence-only phase)

Seven selected complete method bodies were added to the retained official-app evidence. The index now contains 111 records, including 94 method bodies. Application source, packaged APKs and phone state were not changed. Target SHA-256 remains `d08478e8c564624503b440834a40499cd4acdc1c8572e49fe1b4830472ad37a4`. Raw decompilation stays private in `.cache/rea/`; request bindings, source hashes, Evidence IDs and limitations are in `../../docs/ridesync-discovery/evidence-index.json`.

| Method label | Static observation | Consequence |
| --- | --- | --- |
| `nav-C7` | Conditionally makes a bound UI view visible after `G7(context)`. | No projection command or heartbeat appears in this callback; `G7` semantics remain outside this slice. |
| `nav-W9` | Removes previous scheduling through `ea`, creates submission runnable `g0`, and posts it. | Submission setup explicitly replaces a previous task. |
| `nav-ea` | Removes `l4` from handler `k4` and clears the reference in `finally`. | Concrete scheduler cleanup exists; this does not prove all lifecycle paths are correct. |
| `nav-g0-run` | When `U2` and the encoder permit, submits the available bitmap through `k9`. Reposts using profile `frameToSend`, or a 250 ms fallback. | Submission and capture use separate loops. Scheduling alone does not prove delivered FPS or latency. |
| `nav-Y8` | Calls `g9`, then schedules runnable `m` after 1,000 ms when capture state permits. | The initial delay is interpreted through `m.run`, not assumed to be keepalive traffic. |
| `nav-m-run` | In the selected infotainment state, requests a map snapshot while `L3 < 1`, increments that counter, selects 250 ms for profile frame rate 4 or 500 ms otherwise, and reposts. | The one-second initial schedule starts map snapshots, not a demonstrated control heartbeat. Counter reset and complete snapshot callback behavior remain untraced here. |
| `root-h6` | Requires even-length text and converts two-character hexadecimal pairs to bytes. | The previously recovered `m9` forwarding helper converts commands to wire bytes; it does not establish their ordering or acknowledgements. |

These methods extend the previously recovered `B7` rendering-start path. They support independent render scheduling and cleanup, but supply no basis for adding a guessed one-second control heartbeat. RideSync's current route-card refresh remains an experimental profile informed by separate public research; these snapshot callbacks do not validate it.

The next exact static question is control-command forwarding around `m9`, `k9`, and the associated state transitions. Inspect those specific callers using the retained class metadata before requesting more decompilation. A parked TFT export remains necessary to establish accepted startup, acknowledgements and actual displayed output. No manufacturer implementation was copied into RideSync.

Evidence logs: `.cache/logs/run-kb10iex2.log` and `.cache/logs/run-xl9i386b.log`. Matching cached requests were reused. The failed JVM `$` nested-class selector and exact error remain in `.cache/logs/run-d647hp72.log`; retained class metadata established the provider's dotted names, and corrected reads succeeded. The sandboxed MCP child initially closed before analysis (`.cache/logs/run-idp9ltjk.log`); the bounded plan succeeded outside the sandbox.

This is selected static evidence, not runtime proof of TFT compatibility, accuracy, phone-lock behavior, latency or official-app reliability parity. The application did not change, so its existing 35-test delivery results were not rerun or expanded for this evidence-only phase. Google key configuration and the user's physical display/navigation results remain pending.
