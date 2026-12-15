# On-phone diagnostic recorder

The phone is the test recorder. No PC, live ADB connection or internet upload is required during a garage test.

## Capture

Recording starts automatically with the application. Each test session receives a random identifier. Every JSONL record includes schema version, UTC wall time, monotonic elapsed milliseconds, event name and reviewed fields. Monotonic time preserves event ordering when the wall clock changes.

Captured evidence includes:

- Session phase, source/output mode, start/end/error, retry attempts and manual issue markers.
- Permission results/snapshots and local network availability/loss.
- Control segment type, subtype and payload length; sends/receives do not include payload bytes.
- Authentication acceptance, projection requests and explicit experimental startup status.
- Encoder name, configuration, codec format changes and codec-specific failure diagnostics when available.
- Five-second cumulative frame/packet/drop counters, interval output FPS, last encoded-frame age and session duration; final counters at orderly stop.
- Lock/interactive/power-save state, screen/user-present events, battery level, thermal status and process heap usage.
- Default-network handle, Wi-Fi/cellular transport and validation status.
- Passive location accuracy and fix age while Google navigation runs. The passive listener does not request extra GPS fixes.
- Exception classes and source stack frames. Exception messages are deliberately omitted because third-party messages can contain sensitive inputs.
- Uncaught application crashes where the handler can run. A previous session without an orderly end is detected at next launch; this alone cannot distinguish process kill, power loss or crash.

No screenshots, map frames, exact rider coordinates, shared URLs, SSIDs, BSSIDs, Wi-Fi passwords, authentication keys or encrypted payloads are intentionally recorded. Unknown log field names are rejected. Device model/OS/ABI/build flavor are included in an exported metadata file, without a serial number or stable advertising identifier.

## Bound and export

Logs use app-private storage with approximately 1 MiB per file and at most eight files. Files rotate by size or one-day age; the oldest files are pruned on rotation/start when over the count limit or older than seven days. Save the ZIP promptly after each garage test. Opening the app repeatedly can rotate older evidence out. This is bounded troubleshooting storage, not a permanent location history. The recent-events UI holds only the last 80 entries. No app data/log backup or device transfer is enabled.

Open **Diagnostics**, then:

1. **Mark issue now** immediately after noticing a problem. The foreground notification also has a marker action.
2. Stop the test session.
3. **Save diagnostic ZIP** to Downloads/Documents through Android's picker, or **Share ZIP** through a chosen application.
4. Transfer that ZIP to the development PC. No file is uploaded automatically.

The ZIP contains `device.json`, bounded `logs/*.jsonl`, interpretation notes and `sha256.json` for integrity verification. Metadata includes the installed base APK's SHA-256 when readable, so evidence can be matched to the exact delivered binary. Cached exports are bounded to three files. Clearing local logs also deletes cached exports; copies saved/shared outside RideSync remain under the user's control.

You may separately record a photo/video of the TFT and the rough issue time. The app cannot prove what the TFT decoder displayed, observe an OEM's internal Wi-Fi failure reason, capture arbitrary Android system crashes, or write a final record after sudden power loss/SIGKILL. Increasing frame/packet counters measure phone-side work only.

## Analysis procedure

Validate bundle hashes first. Select the session, locate `user.issue_marked`, then compare surrounding phase/control/network/power/codec events using `elapsed_ms`. For screen-off tests, check `locked=true`, frame counters increasing, output FPS and frame age together. For Wi-Fi/auth failures, inspect the finite retry sequence and whether key/status segment lengths were received. Redacted exception messages require correlating stack line numbers with the matching source/build version.

On the PC, a bounded verifier/summary tool is provided:

```sh
python3 ridesync/tools/analyze_bundle.py /path/to/ridesync-diagnostics.zip --output /path/to/analysis.json
```

It verifies every member hash, rejects duplicate/oversized members and unsupported records, and writes session counters, error summaries and windows around issue markers. It does not extract or execute archive contents, and never treats phone counters as TFT display confirmation. Hashes detect corruption; they are not a signature or proof of who created a bundle.

Do not send a complete Android bug report unless separately needed and reviewed: it can contain unrelated private information. This recorder is scoped to RideSync.
