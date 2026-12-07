# PCCC Mobile – Ứng dụng Android Giám sát An toàn Hỏa hoạn ESP32

## 1. Giới thiệu ứng dụng PCCC Mobile

**PCCC Mobile** là ứng dụng Android (Kotlin + Jetpack Compose) thuộc hệ thống IoT cảnh báo sớm hỏa hoạn, đóng vai trò giao diện giám sát, gửi yêu cầu điều khiển và quản lý thiết bị cho nút phần cứng **V1 – khu vực đun nấu** (`esp32s3`, hồ sơ ThingsBoard `PCCC_V1`).

> **Lưu ý an toàn:** Ứng dụng là nguyên mẫu phục vụ học phần và đồ án. Ứng dụng chỉ hiển thị dữ liệu giám sát và gửi yêu cầu điều khiển; mọi quyết định an toàn cuối cùng, kiểm tra điều kiện bảo vệ và chốt khẩn cấp đều được thực thi trực tiếp trên firmware ESP32.

## 2. Các chức năng chính

- **Đăng nhập & bảo vệ phiên ThingsBoard:** Đăng nhập trực tiếp bằng tài khoản `TENANT_ADMIN`; cặp JWT (`token`, `refreshToken`) được mã hóa AES-GCM bằng khóa Android Keystore và lưu cục bộ trong DataStore, tự động làm mới tuần tự khi gặp HTTP 401 và tắt hoàn toàn Android cloud backup/device transfer.
- **Giám sát thời gian thực (REST + WebSocket):** Đồng bộ snapshot ban đầu và nhận cập nhật realtime cho telemetry, thuộc tính thiết bị và trạng thái trực tuyến. Chỉ xem dữ liệu là hợp lệ khi thiết bị đang online, `schema_version = "1"`, mẫu cập nhật trong vòng 90 giây và cờ chất lượng cảm biến tương ứng là `VALID`.
- **Biểu đồ lịch sử nhiệt độ:** Truy vấn dữ liệu timeseries trung bình theo các mốc `1 giờ`, `6 giờ`, `24 giờ`, `7 ngày` (`temp_object_c`, `temp_ambient_c`, `temp_rate_cps`) và hỗ trợ chạm/kéo để xem chi tiết từng điểm đo.
- **Quản lý cảnh báo:** Theo dõi danh sách cảnh báo đang hoạt động và lịch sử cảnh báo `PCCC_*`, lọc theo mức độ (`Khẩn cấp`, `Nặng`, `Nhẹ`) và gửi xác nhận đã tiếp nhận (`ACK`) lên ThingsBoard.
- **Điều khiển relay và van mô phỏng qua RPC:** Thực hiện RPC hai chiều có kiểm tra trạng thái an toàn trước khi gửi (`pcccGetActuatorState`), đối chiếu `bootId` và `stateSeq`, giới hạn thời gian hiệu lực lệnh (`TTL = 3 giây`) và yêu cầu xác nhận người dùng với thao tác tăng rủi ro.
- **Cấu hình Wi-Fi qua Bluetooth (BLE Provisioning):** Quét thiết bị `PCCC-V1-2734`, kết nối Security 1 không PoP (`no_pop`), quét hoặc nhập SSID/mật khẩu Wi-Fi 2,4 GHz và xử lý timeout/hủy bằng cách đóng GATT an toàn ngoài luồng giao diện chính.
- **Quản lý cập nhật firmware (OTA):** Liệt kê các gói firmware `FIRMWARE` tương thích trên ThingsBoard (cùng dòng firmware, phiên bản cao hơn theo `X.Y.Z`, có metadata SHA-256) và gán gói cập nhật cho thiết bị V1.
- **Chẩn đoán mạng nội bộ (LAN Diagnostics):** Phát hiện thiết bị qua NSD (`_pccc-ota._tcp.`), xác minh chứng chỉ X.509/CA cho `pccc-v1.lan`, xác thực bằng token đọc LAN 64 ký tự hex và đọc thông tin phần cứng, sức khỏe, tiến trình OTA, ngoại vi và nhật ký sự kiện qua HTTPS (`:8443`).

## 3. Các màn hình và chức năng tương ứng

| Màn hình | Chức năng |
|---|---|
| **Đăng nhập** | Nhập email/mật khẩu tài khoản quản trị ThingsBoard; khôi phục phiên mã hóa đã lưu. |
| **Tổng quan (`DeviceScreen`)** | Hiển thị trạng thái kết nối, mức độ nguy cơ (`Bình thường`, `Đáng chú ý`, `Cảnh báo`, `Khẩn cấp`, `Chưa xác định`), 6 chỉ số đo (nhiệt độ vật thể, nhiệt độ môi trường, khí/khói, ngọn lửa, hiện diện, chốt khẩn cấp), chất lượng từng cảm biến, đầu ra còi, cụm nút điều khiển relay/van mô phỏng và biểu đồ nhiệt độ 1 giờ gần nhất. |
| **Lịch sử (`HistoryScreen`)** | Chọn khoảng thời gian (`1 giờ`, `6 giờ`, `24 giờ`, `7 ngày`) để xem biểu đồ nhiệt độ vật thể, nhiệt độ môi trường và tốc độ thay đổi nhiệt. |
| **Cảnh báo (`AlarmScreen`)** | Chuyển đổi giữa cảnh báo đang hoạt động và lịch sử, lọc theo mức độ, xem hộp thoại chi tiết và gửi Cloud ACK. |
| **Cài đặt (`PcccApp`)** | Hiển thị thông tin định danh V1, điều hướng tới BLE Wi-Fi, Cập nhật firmware, Chẩn đoán LAN, thông tin phiên và đăng xuất. |
| **Thiết lập Wi-Fi (`ProvisionScreen`)** | Hướng dẫn đưa V1 vào chế độ BOOT (giữ 5 giây), quét BLE `PCCC-V1-2734`, quét/nhập Wi-Fi 2,4 GHz, đếm ngược phiên 180 giây và kiểm tra hoạt động mới trên ThingsBoard. |
| **Cập nhật firmware (`FirmwareScreen`)** | Hiển thị phiên bản đang chạy, `fw_state`, `fw_error`, danh sách gói OTA mới hơn và xác nhận gán gói. |
| **Chẩn đoán LAN (`LanScreen`)** | Quét NSD tìm V1 trong cùng mạng Wi-Fi, chọn tệp chứng chỉ CA/máy chủ, nhập token đọc LAN và hiển thị dữ liệu chẩn đoán HTTPS nội bộ. |

## 4. Kết nối với ThingsBoard và firmware ESP32

- **Máy chủ ThingsBoard:** Ứng dụng kết nối HTTPS/WSS tới `https://iot.cuongdso.id.vn/` (cấu hình tại `ThingsBoard.kt`).
- **Nhận diện thiết bị V1:** Sau khi đăng nhập và kiểm tra quyền `TENANT_ADMIN`, ứng dụng truy vấn `api/tenant/devices?type=PCCC_V1` để tìm đúng thực thể có `name = "esp32s3"`, `type = "PCCC_V1"` và `CLIENT_SCOPE.zone_id = "V1"` (không gán cứng Entity ID).
- **Đồng bộ dữ liệu:** Kết hợp REST (`/api/plugins/telemetry/DEVICE/{id}/values/timeseries`, `attributes/CLIENT_SCOPE`, `attributes/SERVER_SCOPE`) và WebSocket (`/api/ws/plugins/telemetry`) hợp nhất theo timestamp từng trường dữ liệu.
- **Vai trò trong hệ thống IoT:** Firmware ESP32-S3 thu thập cảm biến, chạy bộ suy luận nguy cơ, điều khiển còi/relay/van tại chỗ và đẩy telemetry qua MQTT TLS lên ThingsBoard; PCCC Mobile giao tiếp với ThingsBoard (và trực tiếp với ESP32 qua BLE khi cấu hình Wi-Fi hoặc HTTPS LAN khi chẩn đoán nội bộ).

## 5. Điều khiển relay và servo từ xa

Luồng điều khiển (`DeviceActions.kt`) gồm các bước bảo vệ hai lớp:

1. **Kiểm tra điều kiện tại ứng dụng (`canControl`):** Thiết bị phải online, telemetry mới (`<= 90s`, `schema_version = "1"`), `risk_level = "NORMAL"`, `monitoring_status = "OK"`, `emergency_latched = "false"`, `persistence_health = "1"`, `time_synced = "true"`, `actuator_command_fault = "false"`, không đang chạy OTA, và có cờ capability tương ứng (`rpc_relay_isolate_enabled`, `rpc_relay_power_enabled`, `rpc_valve_close_enabled`, `rpc_valve_open_enabled`). Thao tác tăng rủi ro (`POWER`, `OPEN`) yêu cầu `valve_close_demand = "false"`, riêng `POWER` chỉ mở khóa khi `relay_applied = "ISOLATE"`.
2. **Xác nhận & tiền kiểm (`pcccGetActuatorState`):** Người dùng phải xác nhận hộp thoại với lệnh `POWER` / `OPEN`. App gọi two-way RPC `pcccGetActuatorState` để đối chiếu `bootId`, `stateSeq` và đồng hồ thiết bị (`atMs`).
3. **Gửi lệnh RPC có hạn (`pcccSetRelay` / `pcccSetValve`):** Đính kèm `commandId` (UUID), `expectedBootId`, `expectedStateSeq`, `issuedAtMs` và `expiresAtMs` (`+3000 ms`). Firmware quyết định chấp nhận (`APPLIED`, `NO_CHANGE`) hay từ chối.

Ứng dụng không cho phép giải chốt khẩn cấp, gửi SOS hoặc tắt còi từ xa; trạng thái phản hồi cơ khí được ghi nhận là chưa xác định (`UNKNOWN`).

## 6. Cấu hình Wi-Fi qua Bluetooth

- Quét BLE lọc theo Service UUID `1775244d-6b43-439b-877c-060f2d9bed07` và tên quảng bá `PCCC-V1-2734`.
- Kết nối bằng thư viện Espressif `esp-idf-provisioning-android` (`lib-2.4.4`) với chế độ **Security 1, không dùng PoP (`no_pop`)**.
- Các lời gọi SDK đồng bộ (`connectBLEDevice`, `scanNetworks`, `provision`) được bọc trong `runBleBlockingCall` chạy trên `Dispatchers.IO` kèm timeout và cơ chế ngắt/đóng GATT khi hủy, lỗi hoặc mất kết nối.
- Mật khẩu Wi-Fi chỉ giữ tạm thời trong màn hình thiết lập và bị xóa ngay sau khi gửi hoặc khi đóng phiên.

## 7. Quản lý cập nhật firmware

- Mục **Cập nhật firmware** xuất hiện khi thuộc tính `CLIENT_SCOPE.capabilities` chứa `signed_ota`.
- Ứng dụng truy vấn `GET /api/otaPackages/{deviceProfileId}/FIRMWARE`, lọc các gói cùng `deviceProfileId`, trùng `current_fw_title`, có `dataSize > 0`, thuật toán `SHA256`/`SHA-256` hợp lệ và phiên bản `X.Y.Z` cao hơn phiên bản đang chạy.
- Khi thiết bị ở trạng thái trực tuyến, `NORMAL`, không chốt khẩn cấp và không bận OTA, người dùng có thể xác nhận gán `firmwareId` qua `POST /api/device`. Quá trình tải chunk MQTT, kiểm tra chữ ký/SHA-256 và chuyển phân vùng boot do firmware V1 thực hiện.

## 8. Cấu trúc mã nguồn

```text
.
├── app/
│   ├── build.gradle.kts                      # Cấu hình build module :app và signing qua biến môi trường
│   └── src/main/
│       ├── AndroidManifest.xml               # Khai báo quyền (Internet, Wi-Fi/LAN, BLE) và tắt backup
│       ├── java/vn/cuongdso/pccc/
│       │   ├── MainActivity.kt               # Activity chính và vòng đời foreground/background
│       │   ├── PcccViewModel.kt              # StateFlow điều phối Auth, Dashboard, Telemetry và RPC
│       │   ├── data/
│       │   │   ├── ThingsBoard.kt            # Client HTTPS/WSS ThingsBoard và refresh token
│       │   │   ├── SessionStore.kt           # Mã hóa phiên AES-GCM bằng Android Keystore + DataStore
│       │   │   ├── Monitoring.kt             # Định danh V1, REST/WS telemetry, lịch sử và alarm
│       │   │   ├── DeviceActions.kt          # Safety gate, two-way RPC relay/servo và OTA
│       │   │   └── LanDiagnostics.kt         # NSD và client HTTPS chẩn đoán nội bộ
│       │   └── ui/
│       │       ├── PcccApp.kt                # Điều hướng chính, Đăng nhập, Cài đặt
│       │       ├── DeviceScreens.kt          # Tổng quan, Lịch sử và Cập nhật firmware
│       │       ├── AlarmScreen.kt            # Danh sách, bộ lọc và ACK cảnh báo
│       │       ├── TelemetryChart.kt         # Biểu đồ Canvas tương tác
│       │       ├── ProvisionScreen.kt        # Luồng BLE Wi-Fi provisioning
│       │       ├── BleBlockingCall.kt        # Wrapper chạy lệnh BLE đồng bộ ngoài Main
│       │       ├── LanScreen.kt              # Giao diện chẩn đoán HTTPS LAN
│       │       └── theme/                    # Bảng màu và kiểu chữ Material 3
│       ├── keepRules/rules.keep
│       └── res/                              # Tài nguyên chuỗi, biểu tượng, quy tắc backup
├── gradle/
│   ├── libs.versions.toml                    # Version catalog khóa phiên bản thư viện
│   ├── gradle-daemon-jvm.properties
│   └── wrapper/                              # Gradle Wrapper 9.6.0
├── build.gradle.kts
├── gradle.properties
├── gradlew / gradlew.bat
├── local.properties.example                  # Mẫu cấu hình đường dẫn Android SDK cục bộ
└── settings.gradle.kts
```

## 9. Môi trường và hướng dẫn build

- **Công cụ yêu cầu:** JDK 25 (ví dụ Android Studio JBR), Android SDK Platform 37, Build-Tools 36.0.0, Gradle Wrapper `9.6.0`, AGP `9.5.3`, Kotlin `2.2.10`.
- **Thiết bị mục tiêu:** Android 8.0 trở lên (`minSdk = 26`, `targetSdk = 37`).

Các bước build APK debug:

1. Sao chép `local.properties.example` thành `local.properties` và gán `sdk.dir` tới thư mục Android SDK trên máy (hoặc thiết lập biến môi trường `ANDROID_HOME`).
2. Chạy lệnh build bằng Gradle Wrapper:

   ```powershell
   .\gradlew.bat :app:assembleDebug
   ```

   *(Trên Linux/macOS dùng `./gradlew :app:assembleDebug`)*
3. File APK đầu ra nằm tại `app/build/outputs/apk/debug/app-debug.apk`.
4. Cài đặt lên thiết bị Android đã bật USB Debugging:

   ```powershell
   adb install -r .\app\build\outputs\apk\debug\app-debug.apk
   ```

## 10. Cấu hình và sử dụng ứng dụng

- **Đăng nhập:** Mở ứng dụng và nhập email, mật khẩu tài khoản `TENANT_ADMIN` trên hệ thống ThingsBoard. Thông tin đăng nhập không được lưu trong mã nguồn.
- **Theo dõi & điều khiển:** Sử dụng 4 tab **Tổng quan**, **Lịch sử**, **Cảnh báo**, **Cài đặt**. Chỉ gửi lệnh relay/van khi thiết bị trực tuyến và ở trạng thái `Bình thường`.
- **Cấu hình Wi-Fi BLE:** Vào **Cài đặt → Thiết lập hoặc đổi mạng Wi-Fi**, cấp quyền Bluetooth, giữ nút `BOOT` trên ESP32-S3 trong 5 giây để mở cửa sổ cấu hình 180 giây, chọn `PCCC-V1-2734` và nhập Wi-Fi 2,4 GHz.
- **Chẩn đoán LAN:** Kết nối điện thoại cùng mạng Wi-Fi với thiết bị V1, vào **Cài đặt → Chẩn đoán qua mạng nội bộ**, tìm thiết bị, chọn tệp chứng chỉ CA/máy chủ và nhập token đọc LAN do quản trị viên cấp.

## 11. Giới hạn của nguyên mẫu

- Chỉ hỗ trợ duy nhất nút V1 (`esp32s3` / `PCCC_V1`) với tài khoản `TENANT_ADMIN`; chưa triển khai Customer User/RBAC, multi-tenancy hay device claiming.
- Không tích hợp thông báo đẩy FCM trên Android (cảnh báo nền dựa vào kênh ngoài như Telegram).
- Không có cảm biến phản hồi cơ khí từ relay/van (hiển thị trạng thái đầu ra do firmware báo cáo).
- Cơ chế dọn executor BLE trong `ProvisionScreen.kt` sử dụng reflection gắn với phiên bản `lib-2.4.4`; cần kiểm chứng lại nếu nâng cấp thư viện Espressif.
- Một số luồng phần cứng (ngắt GATT thực tế khi provisioning, kiểm thử OTA trực tiếp với gói mới, chẩn đoán LAN đầy đủ trên subnet thực) phụ thuộc vào thiết bị vật lý đi kèm khi vận hành thực tế.

## 12. Thông tin học phần

- **Đơn vị đào tạo:** Học viện Công nghệ Bưu chính Viễn thông
- **Học phần:** INT14149 – IoT và ứng dụng
- **Đề tài:** Ứng dụng module IoT ESP32 trong cảnh báo sớm hỏa hoạn
- **Nhóm thực hiện:** Nhóm 1.1
- **Giảng viên hướng dẫn:** TS. Nguyễn Tài Tuyên
- **Thời điểm nộp:** Tháng 12/2026
- **Repository firmware bản nộp:** https://github.com/phanmanhcuongdev/esp32-fire-safety-iot/tree/submission