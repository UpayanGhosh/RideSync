# Reliability reference and release gates

Current default: `0.2.0-offline-prototype`, using open-source Mapsforge/BRouter with local regional data. The Google SDK/key/billing gate is superseded. [GOAL.md](GOAL.md) is the updated objective; [OPEN-MAPS.md](OPEN-MAPS.md) describes setup, tests and limits. Physical accuracy, screen-off TFT output, latency and recovery remain unverified.

Previous delivery: `0.1.2-prototype` aligned startup readiness/enable ordering to the recovered u6/u7 paths and covered partial-start cleanup. The evidence index has 114 records / 97 method bodies. See [TFT-STARTUP-TRACE.md](TFT-STARTUP-TRACE.md). Its historical host total was 39; current results are in the artifact manifest. Hardware parity remains unverified.

Updated: 2026-10-25. Objective: reliable single-rider Google navigation projected to a Tripper TFT while the phone is locked. The user requires unit, integration, and stress testing for every developed feature and will perform the physical accuracy, screen-off, and TFT tests.

## Official Royal Enfield reference (initial 104-record pass)

The subsequent focused startup follow-up brings the retained index to 111 records / 94 method bodies. See [TFT-STARTUP-TRACE.md](TFT-STARTUP-TRACE.md). Its snapshot callbacks do not establish a one-second control heartbeat or accepted startup command ordering.

We have selected decompiled method bodies and protocol evidence, not the complete original source or proof of its real-world reliability. The retained analysis contains 104 records, including 87 method bodies. Before this comparison, the official APK's SHA-256 was checked against `../../docs/ridesync-discovery/evidence-index.json`: `d08478e8c564624503b440834a40499cd4acdc1c8572e49fe1b4830472ad37a4`. Six selected method-source hashes were also checked against that index. No duplicate APK decompilation was needed.

| Area | Official app observation from recovered methods | RideSync design and evidence limit |
| --- | --- | --- |
| Phone lifecycle | `nav-onStop` stops capture and projection. `root-o5` acquires partial wake and Wi-Fi locks. | Rendering belongs to a foreground service with a renewing partial wake lock. This is an independent screen-off design; physical continuity is unverified. No conclusion is made about untraced original-app background paths. |
| Frame scheduling | Snapshot scheduling selects 250 ms or 500 ms delays; `gub-f` keeps up to 30 encoded entries. | Google capture is gated at 250 ms; the bitmap mailbox is conflated and the encoder has a dedicated worker. This bounds queued bitmap work, but does not measure or prove lower end-to-end latency. |
| Encoding/transport | `nav-D7` configures surface-input AVC at 526×300; RTP uses a 90 kHz clock with single-NAL/FU-A packetization. | The prototype uses the recovered dimensions and independently implemented AVC/RTP handling. Existing protocol tests and earlier Android encoder instrumentation passed; actual dashboard decoding remains unverified. Stream dimensions are not proof of the panel's safe area. |
| Recovery | Selected authentication paths retry every 3 seconds with five-count caps; `blk-run` closes/returns on receive errors. | Authentication is bounded. RideSync retains route state, retries the same dashboard network and starts a fresh encoder and projection after authentication. The hardware heartbeat and decoder-resynchronization behavior remain open. |
| Startup | Projection commands are recovered, but required metadata, ordering, acknowledgements and firmware obligations are incomplete. | Reduced startup metadata is experimental. Successful authentication or UDP sends cannot establish that the TFT displayed a current image. |
| Accuracy | Recovered rendering and transport methods do not establish positioning accuracy or destination correctness. | URL parsing rejects unsupported/ambiguous inputs and never substitutes viewport center. A single geocoding result can still be the wrong intended location; physical destination/position checks remain necessary. |

Evidence and limitations: [APP-PROTOCOL.md](../../docs/ridesync-discovery/APP-PROTOCOL.md), [COVERAGE.md](../../docs/ridesync-discovery/COVERAGE.md), [evidence-index.json](../../docs/ridesync-discovery/evidence-index.json). These are static observations unless a separate runtime result is explicitly named. Further REA work should answer a specific missing obligation using selected existing methods before acquiring more decompilation.

The comparison identified and removed an unconditional two-hour termination in RideSync's own service. Six service tests cover the duration boundary, startup grace, stale-frame detection, finite wake-lock renewal/expiry, explicit stop/cleanup/cancellation, and eight hours of simulated healthy maintenance. The stress case executes 5,760 ticks, observes 97 timed wake acquisitions, and verifies bounded diagnostic files. The original duration-boundary regression failed before the fix (`.cache/logs/run-98fy8613.log`); the focused suite passed afterward (`.cache/logs/run-a6pknns7.log`). Virtual time and synthetic healthy-frame timestamps are not a physical endurance or encoder/TFT run.

## Current evidence and remaining gates

The Maps import fix is reproduced and documented in [MAPS-IMPORT-FIX.md](MAPS-IMPORT-FIX.md). Its automated coverage includes unit faults/boundaries, a controlled HTTPS integration server, concurrent HTTPS stress, mixed failure/retry stress, and the exact user-supplied short link. Stress remains local; Google services and the motorcycle are not load targets.

The following gates remain open until there is matching evidence for the delivered APK and actual bike/firmware:

1. Configure a restricted Google Navigation SDK key and verify real map rendering. The unconfigured Google APK intentionally disables navigation; the demo renders a test scene only.
2. Establish accepted TFT startup, visible moving output, clipping/attribution, and clean stop. Packets sent are insufficient evidence.
3. Measure display freshness with physical timing/video. Phone encoding counters do not show dashboard presentation time or location truth.
4. Verify destination/waypoint correctness and position behavior at known landmarks, including poor GPS conditions. Reject wrong-road placement, stale positions, or incorrect destinations.
5. Verify locked-phone continuity, cellular coexistence, battery saver, thermal behavior, and a physical session exceeding two hours.
6. Verify failure visibility and controlled recovery for internet loss, dashboard Wi-Fi loss, process/service interruption, and decoder resynchronization. Verify Android Wi-Fi approval behavior with the screen locked and measure when the TFT resumes displaying the route.

Use [GARAGE-TEST.md](GARAGE-TEST.md) and retain APK hashes, diagnostic ZIPs, issue times, and physical observations. Do not label parity with the official app, remote-navigation readiness, 100% real-world accuracy, uninterrupted service, or zero latency as established by the present evidence.
