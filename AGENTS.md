# Agent instructions

Read [README.md](README.md) and the linked [`aidocs/gnd-android-full`](../aidocs/gnd-android-full/) plan before changing architecture.

## Preserve

- **EdgeTX seam:** UI and transport talk only through `com.flyingcomputer.gndfull.edgetx.EdgeTxAdapter`. Real simulator integration replaces `FakeEdgeTxAdapter` / JNI stub; do not embed mixer logic in Activities.
- **USB video:** Channel 0 remains receive-only `rtp-h264-v1` per RGP4 v2 (ported from `gnd-android`). One USB reader/writer, per-channel credits and bounded workers.
- **Safety:** Opening the hamburger menu or losing focus must call `ControlSession.setMenuOpen(true)` / failsafe paths — never leave stale stick output armed. Stick moves and releases always reach EdgeTX, also while driving is blocked; `ControlSession` gates what is sent, and stops sending when the UI thread misses its heartbeat (`uiHeartbeat`, 300 ms).
- **Native lock:** nothing EdgeTX calls back into (audio, LCD notify) may take `EdgeTxWasmHost::mutex`: `simuStop()` joins those threads while it is held.
- **RC frames:** sent with `trySendLatest`, so a USB stall never replays old sticks. An error in one USB channel's handler must not close the session.
- **Modes:** RC, CLI and FILES are implemented; PLN stays explicitly unavailable until implemented. CLI and FILES keep driving blocked (`setMenuOpen(true)`) while shown; `setLinkHold(true)` keeps disarmed hold frames (steering centre, throttle 0) going so the rover link and telemetry stay up.

## Verify

Use the Gradle and CMake commands in README. Hardware phone/P4 tests are not claimed by CI.
