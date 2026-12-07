package vn.cuongdso.pccc.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import vn.cuongdso.pccc.Dashboard
import vn.cuongdso.pccc.PcccViewModel
import vn.cuongdso.pccc.data.*
import vn.cuongdso.pccc.errorMessage

@Composable
internal fun DeviceScreen(
    device: Device, state: Dashboard, vm: PcccViewModel, busy: Boolean
) {
    var confirm by remember(device.id) { mutableStateOf<Action?>(null) }
    val current = state.connected && device.fresh(state.now)
    fun live(key: String) = device.value(key).takeIf { current }
    fun sensor(key: String, quality: String) = device.sensor(key, quality, state.now).takeIf { current }
    Page {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(connectionLabel(device, state), color = MaterialTheme.colorScheme.primary)
            Text("V1 · ${device.firmware ?: "Chưa rõ firmware"}",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Block("Khu vực đun nấu") {
            RiskLabel(device.visibleRisk(state))
            Text(device.updated?.let { "Mẫu gần nhất ${date(it)}" } ?: "Chưa nhận được dữ liệu",
                style = MaterialTheme.typography.bodySmall)
            if (state.realtime) Text("Đang nhận dữ liệu trực tiếp", style = MaterialTheme.typography.bodySmall)
        }
        val measurements = listOf(
            "Nhiệt độ vật thể" to sensor("temp_object_c", "gy906_quality")?.let { number(it, "°C") },
            "Nhiệt độ môi trường" to sensor("temp_ambient_c", "gy906_quality")?.let { number(it, "°C") },
            "Khí / khói" to signal(sensor("gas_detected", "mq2_quality"), "Phát hiện", "Không phát hiện"),
            "Ngọn lửa" to signal(sensor("flame_detected", "flame_quality"), "Phát hiện", "Không phát hiện"),
            "Hiện diện" to signal(sensor("presence", "radar_quality"), "Có người", "Chưa phát hiện"),
            "Chốt khẩn cấp" to signal(live("emergency_latched"), "Đang chốt", "Không chốt")
        )
        measurements.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                pair.forEach { (label, value) ->
                    OutlinedCard(Modifier.weight(1f)) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(label, style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(value ?: "Chưa xác định", style = MaterialTheme.typography.titleSmall)
                        }
                    }
                }
            }
        }
        Block("Trạng thái cảm biến") {
            Line("Giám sát", qualityLabel(live("monitoring_status")))
            Line("Cảm biến nhiệt", qualityLabel(live("gy906_quality")))
            Line("Cảm biến khí / khói", qualityLabel(live("mq2_quality")))
            Line("Cảm biến ngọn lửa", qualityLabel(live("flame_quality")))
            Line("Cảm biến hiện diện", qualityLabel(live("radar_quality")))
            Line("Đầu ra còi", signal(live("buzzer_output_on"), "Đang bật", "Đang tắt"))
        }
        Block("Điều khiển bảo vệ") {
            Line("Đầu ra relay", when (live("relay_applied")) {
                "ISOLATE" -> "Ngắt điện"; "POWER" -> "Cấp điện"; else -> null
            })
            Line("Đầu ra van mô phỏng", when (live("valve_applied")) {
                "OPEN" -> "Mở"; "CLOSED" -> "Đóng"; else -> null
            })
            Text("Chưa có phản hồi xác nhận trạng thái cơ khí.",
                style = MaterialTheme.typography.bodySmall)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            val available = Action.entries.filter { device.hasControls && device.attributes[it.flag]?.value == "true" }
            if (available.none { device.canControl(it, state.now) && current }) {
                Text("Điều khiển đang bị khóa do trạng thái bảo vệ hoặc thiếu dữ liệu hiện tại.")
            }
            available.groupBy { it.relay }.values.forEach { group ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    group.forEach { action ->
                        OutlinedButton(
                            onClick = { if (action.increasesRisk) confirm = action else vm.control(device, action) },
                            enabled = current && !busy && device.canControl(action, state.now),
                            modifier = Modifier.weight(1f)
                        ) { Text(action.label) }
                    }
                }
            }
        }
        RecentTemperature(vm, device.id, state.connected)
    }
    confirm?.let { action ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(action.label) },
            text = { Text("Gửi lệnh tới đầu ra của mô hình thử nghiệm tại ${device.label.lowercase()}?") },
            confirmButton = {
                TextButton(onClick = { confirm = null; vm.control(device, action) },
                    enabled = current && !busy && device.canControl(action, state.now)) { Text("Gửi lệnh") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Hủy") } }
        )
    }
}

private fun qualityLabel(value: String?): String? = when (value) {
    "VALID", "OK" -> "Hoạt động"
    "INITIALIZING" -> "Đang khởi tạo"
    "STALE" -> "Dữ liệu cũ"
    "INVALID", "FAULT" -> "Lỗi"
    "DEGRADED" -> "Giảm chất lượng"
    else -> null
}

private fun signal(value: String?, yes: String, no: String) = when (value) {
    "true" -> yes
    "false" -> no
    else -> null
}

@Composable
private fun RecentTemperature(vm: PcccViewModel, id: String, connected: Boolean) {
    val recent by produceState<Result<History>?>(null, id, connected) {
        if (connected) {
            while (true) {
                value = load { vm.history(id, 1) }
                delay(60_000)
            }
        }
    }
    val history = recent?.getOrNull()
    if (history != null) {
        TelemetryChart("Diễn biến nhiệt độ · 1 giờ", "°C",
            history.data["temp_object_c"].orEmpty(), history, compact = true)
    } else Block("Diễn biến nhiệt độ · 1 giờ") {
        if (connected && recent == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else Text("Chưa tải được biểu đồ nhiệt độ.")
    }
}

@Composable
internal fun HistoryScreen(vm: PcccViewModel, id: String) {
    var hours by remember { mutableIntStateOf(1) }
    var retry by remember { mutableIntStateOf(0) }
    val history by produceState<Result<History>?>(null, id, hours, retry) {
        value = null
        value = load { vm.history(id, hours) }
    }
    Page {
        Text("Khoảng thời gian", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(1 to "1 giờ", 6 to "6 giờ", 24 to "24 giờ", 168 to "7 ngày").forEach { (span, label) ->
                FilterChip(selected = hours == span, onClick = { hours = span }, label = { Text(label) })
            }
        }
        val result = history
        when {
            result == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            result.isFailure -> {
                Text(errorMessage(result.exceptionOrNull() as Exception))
                TextButton(onClick = { retry++ }) { Text("Thử lại") }
            }
            else -> {
                val range = result.getOrThrow()
                TelemetryChart("Nhiệt độ vật thể", "°C", range.data["temp_object_c"].orEmpty(), range)
                TelemetryChart("Nhiệt độ môi trường", "°C", range.data["temp_ambient_c"].orEmpty(), range)
                val rate = range.data["temp_rate_cps"].orEmpty()
                if (rate.isNotEmpty()) TelemetryChart("Tốc độ thay đổi nhiệt", "°C/s", rate, range)
            }
        }
    }
}

@Composable
internal fun FirmwareScreen(vm: PcccViewModel, device: Device, state: Dashboard, busy: Boolean) {
    var retry by remember { mutableIntStateOf(0) }
    var confirm by remember { mutableStateOf<FirmwarePackage?>(null) }
    var requested by remember { mutableStateOf<FirmwarePackage?>(null) }
    val packages by produceState<Result<List<FirmwarePackage>>?>(null, device.id, device.firmware,
        device.value("current_fw_title"), retry) {
        value = null
        value = load { vm.packages(device) }
    }
    val canUpdate = state.connected && device.risk(state.now) == Risk.NORMAL &&
        device.value("monitoring_status") == "OK" && device.value("emergency_latched") == "false" &&
        device.value("persistence_health") == "1" && device.value("fw_state") !in otaBusy
    Page {
        Block(device.label) {
            Line("Phiên bản đang chạy", device.firmware)
            Line("Dòng firmware", device.value("current_fw_title"))
            Line("Kết nối", connectionLabel(device, state))
            Line("Trạng thái cập nhật", otaLabel(device.value("fw_state")))
            device.value("fw_error")?.takeIf { it.isNotBlank() }?.let { Line("Lỗi firmware", it) }
            requested?.let { pkg ->
                Line("Phiên bản yêu cầu", pkg.version)
                if (device.firmware == pkg.version && device.online == true && device.value("fw_state") == "UPDATED") {
                    Text("Thiết bị đã báo lại phiên bản sau khi cập nhật.")
                }
            }
        }
        if (busy || packages == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (!canUpdate) Text("Cập nhật chỉ khả dụng khi thiết bị trực tuyến và đang ở trạng thái bình thường.")
        packages?.fold(
            onSuccess = { list ->
                if (list.isEmpty()) Text("Không có gói mới hơn phù hợp với hồ sơ và dòng firmware của thiết bị.")
                list.forEach { pkg ->
                    OutlinedButton(onClick = { confirm = pkg }, enabled = canUpdate && !busy,
                        modifier = Modifier.fillMaxWidth()) { Text("Chọn phiên bản ${pkg.version}") }
                }
            },
            onFailure = { Text(errorMessage(it as Exception)) }
        )
        TextButton(onClick = { retry++ }) { Text("Tải lại danh sách gói") }
    }
    confirm?.let { pkg ->
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text("Yêu cầu cập nhật firmware") },
            text = { Text("Gán phiên bản ${pkg.version} cho ${device.label}? Thiết bị có thể khởi động lại.") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    vm.updateFirmware(device, pkg) { requested = pkg }
                }, enabled = canUpdate && !busy) { Text("Gán gói cập nhật") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Hủy") } })
    }
}

internal fun otaLabel(state: String?): String? = when (state) {
    "QUEUED", "INITIATED" -> "Đang chờ tải"
    "DOWNLOADING", "RECEIVING" -> "Đang tải"
    "DOWNLOADED" -> "Đã tải"
    "VERIFIED", "VERIFYING" -> "Xác minh gói"
    "UPDATING", "WRITING", "READY_TO_REBOOT" -> "Cập nhật hoặc đang chờ khởi động lại"
    "UPDATED", "CONFIRMED" -> "Đã xác nhận phiên bản"
    "PENDING_VERIFICATION" -> "Chờ xác nhận sau khởi động"
    "FAILED" -> "Cập nhật thất bại"
    "INTERRUPTED" -> "Gián đoạn"
    "ROLLBACK" -> "Đã quay về bản trước"
    "IDLE" -> "Đang rảnh"
    else -> null
}

internal suspend fun <T> load(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: Exception) {
    if (e is CancellationException) throw e
    Result.failure(e)
}
