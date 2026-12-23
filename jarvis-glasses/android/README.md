# JARVIS Glasses — Android client

Kotlin app for the phone (Galaxy Z Flip 5; Note 20 as spare). It is the bridge between the glasses and
the Windows PC: voice in/out in Hebrew, camera capture (glasses or phone), secure link to the PC.

## Build

Requirements: JDK 17+ (Android Studio's bundled JBR works), Android SDK platform 35 + build-tools 35.

```
cd jarvis-glasses/android
./gradlew :app:assembleDebug          # → app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:testDebugUnitTest      # JVM unit tests (no device needed)
JARVIS_PYTHON=/path/to/python ./gradlew :app:testDebugUnitTest   # + contract test against the real PC server
```

Set `sdk.dir` in `local.properties` (not committed) or `ANDROID_HOME`.

Install on the phone: enable Developer options → USB debugging, then `adb install -r app-debug.apk`,
or copy the APK to the phone and open it (allow "install unknown apps" for the file manager once).

No signing keys are stored in Git. For a release build, create a keystore locally and sign with
`apksigner`; keep the keystore out of the repository.

## What it does

| Area | Status |
|---|---|
| Pairing by QR (or pasted JSON) with the PC; TLS pinned to the PC's certificate fingerprint | implemented, tested (unit + contract test vs Python server) |
| Token stored encrypted with an Android Keystore AES-GCM key; backups disabled | implemented, not device-tested |
| Auto-reconnect with jittered backoff, outbox resend, exactly-once on the PC, host rotation (LAN / Tailscale), network callback | implemented, tested |
| Hebrew speech recognition (system recogniser, `he-IL`) and Hebrew TTS, with actionable errors when Hebrew is missing | implemented, **unverified on device** |
| Configurable wake word (fuzzy match on transcripts; same algorithm and vectors as the PC) | implemented, tested (shared golden vectors) |
| Push-to-talk, hands-free mode in a foreground service | implemented, **unverified on device** |
| Confirmation dialog + voice "כן/לא" for sensitive / destructive / external actions | implemented; protocol tested |
| Phone camera / gallery capture as a stand-in for the glasses camera | implemented, **unverified on device** |
| Offline colour naming on the phone when the PC is unreachable | implemented, tested (shared golden vectors) |
| Mock glasses (synthetic scenes, fault injection) | implemented, tested |
| LensMoo / XKOENPRO glasses over Bluetooth SPP: handshake, battery, photo download, AI button | ported from CyanBridge PR #32, tested against a simulator only; **unverified on real glasses** |
| TuneBuds / AB Mate family | identification only; not implemented |
| Glasses display | not assumed; no evidence one exists |
| Audio through the glasses (HFP/SCO) | experimental toggle, **untested** |

See `../HARDWARE_VALIDATION.md` for the on-device checklist.
