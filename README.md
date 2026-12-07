# PCCC Mobile – ESP32 Fire Safety IoT

Android companion application (Kotlin + Jetpack Compose) for monitoring and managing the V1 cooking-area ESP32-S3 fire-safety IoT prototype (`esp32s3`, ThingsBoard profile `PCCC_V1`, BLE `PCCC-V1-2734`, mDNS `pccc-v1-2734.local`).

> **Scope & Safety Notice:** This application is an academic prototype acting as a remote monitoring, command-request, and device-management interface. Final safety decisions, interlocks, emergency latching, and actuator enforcement reside strictly on the ESP32 firmware. This project is not a certified commercial fire-safety product.

## Project Overview

PCCC Mobile connects to a ThingsBoard server over HTTPS and WebSockets (`wss://`) to observe live telemetry, historical temperature trends, and device alarms for the V1 node, send pre-validated relay and simulated valve RPC commands, provision Wi-Fi credentials over Bluetooth Low Energy (BLE), trigger native ThingsBoard OTA assignments, and inspect local diagnostics over NSD/HTTPS on the same LAN.

## Key Features

- **ThingsBoard Authentication & Encrypted Session:** Direct login with a ThingsBoard Tenant Administrator (`TENANT_ADMIN`) account; access/refresh JWTs are encrypted via AES-GCM with an Android Keystore key and stored in Preferences DataStore.
- **Realtime Monitoring:** Combines REST telemetry/attribute snapshots with WebSocket (`LATEST_TELEMETRY`, `SERVER_SCOPE`, `CLIENT_SCOPE`) updates, enforcing device online checks, `schema_version = "1"`, 90-second freshness, and per-sensor quality timestamps (`VALID`).
- **Historical Charts:** Queries averaged timeseries (`temp_object_c`, `temp_ambient_c`, `temp_rate_cps`) over `1h`, `6h`, `24h`, and `7d` windows with interactive tap/drag inspection on a custom Compose Canvas chart.
- **Alarm Management:** Lists active and historical `PCCC_*` alarms filtered by severity (`CRITICAL`, `MAJOR`, `MINOR`) and performs ThingsBoard Cloud ACK (`POST /api/alarm/{id}/ack`). Cloud ACK does not release firmware emergency latches.
- **Safety-Gated Actuator Control:** Sends two-way RPC commands for relay (`ISOLATE` / `POWER`) and simulated valve (`CLOSED` / `OPEN`) after fresh snapshot checks, `pcccGetActuatorState` pre-flight validation (`bootId`, `stateSeq`, device clock), user confirmation for risk-increasing actions, and a 3-second command TTL.
- **BLE Wi-Fi Provisioning:** Discovers `PCCC-V1-2734` (Espressif Security 1 without PoP), scans or accepts 2.4 GHz Wi-Fi credentials, executes blocking SDK calls off the main thread with finite timeouts, and cleans up GATT and transport resources on cancellation, timeout, or error.
- **OTA Firmware Management:** Lists strictly newer compatible `FIRMWARE` packages with SHA-256 checksum metadata from ThingsBoard and assigns `firmwareId` to the V1 device after confirmation.
- **LAN Diagnostics:** Discovers `_pccc-ota._tcp.` via Android NSD, verifies the `pccc-v1.lan` X.509 certificate/CA provided by the user, authenticates with a 64-hex read token, and retrieves device, health, OTA progress, peripheral, and event log reports over HTTPS (`:8443`).

## Application Screens

- **Login Screen:** ThingsBoard email/password login and encrypted session restoration.
- **Overview (`Tổng quan`):** Connection and freshness indicator, risk badge, sensor measurements (`temp_object_c`, `temp_ambient_c`, `gas_detected`, `flame_detected`, `presence`, `emergency_latched`), sensor quality states, buzzer output, protective relay/valve controls, and compact 1-hour temperature chart.
- **History (`Lịch sử`):** Selectable `1h` / `6h` / `24h` / `7d` timeseries charts with touch point inspection.
- **Alarms (`Cảnh báo`):** Active/archive toggle, severity filter chips, alarm detail dialog, and Cloud ACK action.
- **Settings (`Cài đặt`):** V1 device metadata, navigation to secondary screens, session status, and logout.
- **Wi-Fi Setup (`Thiết lập Wi-Fi`):** BLE scan, Security 1 provisioning workflow, 180-second session countdown, and ThingsBoard activity verification.
- **Firmware Update (`Cập nhật firmware`):** Current firmware status (`fw_state`, `fw_error`) and compatible OTA package assignment.
- **LAN Diagnostics (`Chẩn đoán LAN`):** NSD discovery, certificate picker, read-token input, and local HTTPS diagnostic views.

## Architecture and Technology Stack

- **Language & UI:** Kotlin (`2.2.10`), Jetpack Compose (`BOM 2026.02.01`), Material 3, Navigation Compose (`2.9.7`), ViewModel + `StateFlow`, Coroutines.
- **Networking & Storage:** Retrofit (`3.0.0`), OkHttp (`4.12.0`), AndroidX DataStore Preferences (`1.2.1`), Android Keystore (`AES/GCM/NoPadding`).
- **IoT & Connectivity:** Espressif Provisioning Android SDK (`lib-2.4.4`), EventBus (`3.3.1`), Android `NsdManager`, `ConnectivityManager`.
- **Android SDK:** `minSdk = 26`, `compileSdk = 37`, `targetSdk = 37`, JVM target `11`, Gradle Wrapper `9.6.0`, AGP `9.5.3`.

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for component details.

## ThingsBoard Integration

- **Base URL:** Configured in `app/src/main/java/vn/cuongdso/pccc/data/ThingsBoard.kt` (`https://iot.cuongdso.id.vn/`).
- **Entity Discovery:** Queries `api/tenant/devices?type=PCCC_V1` and selects the single device matching `name = "esp32s3"`, `type = "PCCC_V1"`, and optional `CLIENT_SCOPE.zone_id = "V1"`. Entity IDs are never hardcoded.
- **Auth & Token Lifecycle:** Login via `api/auth/login`, role validation (`TENANT_ADMIN`) via `api/auth/user`, and mutex-serialized `401` refresh via `api/auth/token`. Cloud backup and device transfer are disabled in `AndroidManifest.xml`.

## Remote Monitoring and Actuator Control

- **Monitoring:** Combines `GET /api/plugins/telemetry/DEVICE/{id}/values/timeseries` and `attributes/{scope}` with WebSocket subscriptions to `LATEST_TELEMETRY`, `SERVER_SCOPE`, and `CLIENT_SCOPE`.
- **Actuator Control:** Before sending `pcccSetRelay` or `pcccSetValve` via `POST /api/rpc/twoway/{id}`, the app checks attribute flags (`actuator_rpc_version = "1"` and per-action flags), verifies telemetry freshness and `risk_level == NORMAL`, queries `pcccGetActuatorState` to match `bootId` and `stateSeq`, attaches a `commandId` and 3-second `expiresAtMs`, and refreshes state afterward.
- **Safety Boundaries:** Remote emergency unlatch, SOS, and siren mute are intentionally omitted. Actuator feedback is not mechanically confirmed (`UNKNOWN` / UI displays firmware-reported output only).

## BLE Wi-Fi Provisioning

- Filters BLE scans by service UUID `1775244d-6b43-439b-877c-060f2d9bed07` and device name `PCCC-V1-2734`.
- Enforces `Security 1` without PoP (`no_pop`) and runs blocking `ESPDevice` entry points (`connectBLEDevice`, `scanNetworks`, `provision`) inside `Dispatchers.IO` + `runInterruptible` with timeouts (`10s` per blocking call, `25s` Wi-Fi scan result, `180s` provisioning window).
- On timeout, error, cancellation, or disconnect, closes GATT and interrupts the pinned `lib-2.4.4` transport dispatcher while discarding stale session callbacks.

## OTA Firmware Management

- Visible when `CLIENT_SCOPE.capabilities` includes `signed_ota`.
- Queries `GET /api/otaPackages/{profileId}/FIRMWARE`, filtering by matching `deviceProfileId`, `title == current_fw_title`, `dataSize > 0`, `SHA256`/`SHA-256` checksum format, and strictly newer `X.Y.Z` version.
- Assigns the selected package by updating `firmwareId` via `POST /api/device` when the device is online, `NORMAL`, unlatched, and not currently in an active OTA state.

## Repository Structure

```text
.
├── app/
│   ├── build.gradle.kts
│   └── src/
│       ├── androidTest/java/vn/cuongdso/pccc/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── java/vn/cuongdso/pccc/
│       │   │   ├── MainActivity.kt
│       │   │   ├── PcccViewModel.kt
│       │   │   ├── data/
│       │   │   └── ui/
│       │   ├── keepRules/rules.keep
│       │   └── res/
│       └── test/java/vn/cuongdso/pccc/
├── docs/
│   ├── ARCHITECTURE.md
│   └── BUILD_AND_RELEASE.md
├── gradle/
│   ├── libs.versions.toml
│   ├── gradle-daemon-jvm.properties
│   └── wrapper/
├── build.gradle.kts
├── gradle.properties
├── gradlew
├── gradlew.bat
├── local.properties.example
└── settings.gradle.kts
```

## Configuration

- Copy `local.properties.example` to `local.properties` and configure `sdk.dir` to point to your Android SDK directory (or provide `ANDROID_HOME` / `ANDROID_SDK_ROOT`).
- Runtime credentials (ThingsBoard account, Wi-Fi SSID/password, LAN CA/certificate, and LAN read token) are entered by the user on the device and are not stored in source or configuration files.
- Release signing uses environment variables (`PCCC_RELEASE_STORE_FILE`, `PCCC_RELEASE_STORE_PASSWORD`, `PCCC_RELEASE_KEY_ALIAS`, `PCCC_RELEASE_KEY_PASSWORD`); see [docs/BUILD_AND_RELEASE.md](docs/BUILD_AND_RELEASE.md).

## Build and Installation

1. Ensure JDK 25 (e.g., Android Studio JBR) and Android SDK Platform 37 are available.
2. Build debug APK, run unit tests, and run lint:

   ```powershell
   .\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lint
   ```

3. Install on a connected Android 8.0+ (API 26+) device:

   ```powershell
   adb install -r .\app\build\outputs\apk\debug\app-debug.apk
   ```

## Known Limitations

- **Single-Device Scope:** Hard-scoped to V1 (`esp32s3` / `PCCC_V1`) using a `TENANT_ADMIN` account; Customer User/RBAC, multi-tenancy, and device claiming are out of scope.
- **No In-App Push Notifications:** FCM is not implemented; background alerts rely on external notification channels (such as Telegram configured outside the app).
- **No Mechanical Feedback:** Actuator control displays firmware-reported output states only; mechanical confirmation is not available (`UNKNOWN`).
- **Espressif SDK Cleanup Coupling:** `ProvisionScreen` uses reflection on `ESPDevice.transport.dispatcherThreadPool` specific to `lib-2.4.4`; upgrading that dependency requires re-verifying timeout/cancellation cleanup.
- **Prototype Verification Boundaries:** Unit tests verify contract parsing, safety-gating logic, and blocking BLE coroutine interruption on host; full live hardware acceptance (BLE disconnect/rollback, physical relay/servo, live OTA flash, and LAN HTTPS diagnostics) depends on paired hardware testing.

## Related Firmware Repository

- ESP32 Fire Safety IoT Firmware: https://github.com/phanmanhcuongdev/esp32-fire-safety-iot