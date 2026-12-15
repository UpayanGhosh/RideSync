# Prototype architecture and limits

Current default: open-source offline navigation. See [GOAL.md](GOAL.md) and [OPEN-MAPS.md](OPEN-MAPS.md).

```mermaid
flowchart LR
    U[Phone controls and shared destination] --> P[Offline route preparation]
    F[Local map and road data] --> P
    G[Android GPS] --> P
    P --> S[Foreground session service]
    G --> M[Mapsforge Canvas and route progress]
    F --> M
    S --> M
    M --> B[Conflated owned bitmap]
    D[Independent test pattern] --> B
    B --> E[Dedicated EGL and AVC encoder]
    E --> R[RTP on dashboard-bound UDP socket]
    R --> T[Tripper TFT]
    S --> L[Private diagnostic recorder]
```

The phone UI handles destination confirmation, data imports, permissions, session controls and diagnostic export. It has no visible map screen. Coordinate-based routing uses pinned BRouter code and regional `.rd5` files. Names can use the optional platform geocoder during preparation; Google Maps short-link expansion remains a separate network operation. Neither is a paid navigation SDK dependency.

The service owns the Mapsforge view, drawn into a fixed 526×300 bitmap without a window, virtual display or MediaProjection. A 250 ms output schedule and a phone-density-independent map scale feed the existing encoder worker. Maps/route data is local; rendering does not request public map tiles. A fresh actual GPS point drives the marker and bounded route-progress estimation. Stale/inaccurate fixes are explicit. BRouter maneuvers, local off-route recalculation, coverage checks, stop snapping limits and original-destination arrival checks are covered by host tests.

The producer copies each frame before handing it to a conflated mailbox. Older undelivered frames are recycled. The dedicated encoder worker owns EGL/MediaCodec and normalizes AVC output for RTP. This bounds bitmap backlog; it does not prove dashboard presentation time. Local test mode discards encoded data and is not a dashboard decoder.

The dashboard path uses an explicitly selected Wi-Fi network and bound control/video sockets, bounded authentication, candidate startup metadata and the observed readiness/enable ordering. Complete startup acknowledgement, firmware compatibility and automatic reconnection remain unresolved. Dashboard Wi-Fi loss stops the session; it requires a manual restart. Packet sends and fresh encoder output cannot prove that a current image reached the TFT.

A partial wake lock is acquired with a finite timeout and renewed during service maintenance. Explicit stop/cancellation and frame-stall handling remain. The former unconditional two-hour stop is removed. Eight simulated hours test the maintenance logic; physical phone-lock and endurance behavior still require the user's tests.

Diagnostics record connection, permission, encoder/frame, network, lock/power, thermal and GPS-quality metadata without deliberately logging precise positions, map links, credentials or packet contents. Imported map/routing files are private app data and are not diagnostic ZIP members. No automatic diagnostic upload is implemented.

Host evidence includes actual local-road routing, native map rendering, simulated GPS/time, real local HTTPS/UDP, controlled faults and bounded stress. It does not establish physical accuracy, accepted TFT startup, visible attribution/safe area, screen-off map continuity, end-to-end latency or official-app reliability parity. Those remain acceptance gates in [GARAGE-TEST.md](GARAGE-TEST.md).
