# Architecture

PCCC Mobile is a single-module (`:app`) Android application built with Kotlin and Jetpack Compose (Material 3). A single `PcccViewModel` exposes immutable UI state via `StateFlow` and coordinates transport adapters in `data/`.

```mermaid
flowchart LR
    UI["Compose UI (4 tabs + secondary flows)"] --> VM["PcccViewModel (StateFlow)"]
    VM --> TB["ThingsBoard REST & WSS"]
    VM --> BLE["Espressif BLE Security 1"]
    VM --> LAN["Android NSD & HTTPS LAN"]
    VM --> KEY["Android Keystore + Encrypted DataStore"]
```

## Layers and Components

- `MainActivity.kt`: Hosts `PcccApp`, enables edge-to-edge layout, and reports foreground/background lifecycle transitions to `PcccViewModel`.
- `PcccViewModel.kt`: Manages authentication state, network availability (`ConnectivityManager`), foreground REST polling + WebSocket live updates, alarm polling, and serialized action execution.
- `data/SessionStore.kt`: Encrypts ThingsBoard access/refresh tokens with AES-GCM backed by an Android Keystore key (`pccc.thingsboard.session.v1`) and persists them in Preferences DataStore (`pccc_session`).
- `data/ThingsBoard.kt`: Retrofit/OkHttp HTTPS client (`followRedirects = false`) and WebSocket factory, with mutex-serialized `401` token refresh.
- `data/Monitoring.kt`: Discovers the `esp32s3` (`PCCC_V1`) device, fetches latest telemetry/attributes, queries averaged timeseries history, polls alarms, and merges WebSocket telemetry updates by per-key timestamp.
- `data/DeviceActions.kt`: Implements client-side safety gating (`canControl`), pre-flight state verification (`pcccGetActuatorState` checking `bootId`/`stateSeq`), time-bounded two-way RPC commands (`pcccSetRelay`, `pcccSetValve` with 3s TTL), and ThingsBoard OTA package filtering/assignment.
- `data/LanDiagnostics.kt`: Discovers `_pccc-ota._tcp.` via Android `NsdManager`, validates device TXT metadata, pins DNS resolution for `pccc-v1.lan` to the discovered IPv4 host, and queries HTTPS diagnostics using a user-supplied X.509 certificate and 64-hex read token.
- `ui/ProvisionScreen.kt` & `ui/BleBlockingCall.kt`: Isolates Espressif `lib-2.4.4` blocking GATT calls on `Dispatchers.IO` with `runInterruptible` and explicit timeouts, validates `Security 1 / no_pop`, and cleans up GATT and the pinned transport executor on timeout, error, or cancellation.

## Safety and Security Boundaries

- Final safety enforcement (interlocks, emergency latch, command expiry) resides in the ESP32 firmware.
- Telemetry samples are only treated as valid when the device is online, `schema_version == "1"`, sample age is within 90 seconds, and the matching sensor quality flag is `VALID` at the same timestamp.
- Android cloud backup and device-to-device transfer are disabled (`android:allowBackup="false"`, `backup_rules.xml`, `data_extraction_rules.xml`).