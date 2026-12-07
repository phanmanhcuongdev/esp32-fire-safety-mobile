package vn.cuongdso.pccc.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import vn.cuongdso.pccc.Dashboard
import vn.cuongdso.pccc.PcccViewModel
import vn.cuongdso.pccc.data.Alarm
import vn.cuongdso.pccc.errorMessage

@Composable
internal fun AlarmScreen(vm: PcccViewModel, state: Dashboard, busy: Boolean) {
    var archive by remember { mutableStateOf(false) }
    var severity by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    val history by produceState<Result<List<Alarm>>?>(null, archive, retry, state.device?.id) {
        value = null
        if (archive) value = load { vm.allAlarms() }
    }
    val source = if (archive) history?.getOrNull().orEmpty() else state.active
    val list = source.filter { severity == null || it.severity == severity }
    Page {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !archive, onClick = { archive = false }, label = { Text("Đang hoạt động") })
            FilterChip(selected = archive, onClick = { archive = true }, label = { Text("Lịch sử") })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(null to "Mọi mức", "CRITICAL" to "Khẩn cấp", "MAJOR" to "Nặng", "MINOR" to "Nhẹ").forEach { (key, label) ->
                FilterChip(severity == key, { severity = key }, { Text(label) })
            }
        }
        when {
            archive && history == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            !archive && !state.alarmsKnown -> Text("Đang chờ dữ liệu cảnh báo từ ThingsBoard.")
            archive && history?.isFailure == true -> {
                Text(errorMessage(history?.exceptionOrNull() as Exception))
                TextButton(onClick = { retry++ }) { Text("Thử lại") }
            }
            list.isEmpty() -> Text("Không có cảnh báo phù hợp.")
        }
        list.forEach { alarm ->
            Card(onClick = { selected = alarm.id }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(alarmLabel(alarm.type), style = MaterialTheme.typography.titleMedium)
                    Text(severityLabel(alarm.severity))
                    Text("${date(alarm.time)} • ${ackLabel(alarm)}")
                }
            }
        }
    }
    source.find { it.id == selected }?.let { alarm ->
        AlertDialog(onDismissRequest = { selected = null }, title = { Text(alarmLabel(alarm.type)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(severityLabel(alarm.severity))
                    Text(date(alarm.time))
                    Text(if (alarm.cleared) "Cảnh báo đã kết thúc" else "Cảnh báo đang hoạt động")
                    Text(ackLabel(alarm))
                    Text("Xác nhận tiếp nhận trên ThingsBoard. Chốt khẩn cấp được xử lý tại thiết bị.")
                }
            },
            confirmButton = {
                if (!alarm.ack) TextButton(onClick = {
                    vm.acknowledge(alarm) { retry++; selected = null }
                }, enabled = !busy) { Text("Xác nhận đã tiếp nhận") }
            },
            dismissButton = { TextButton(onClick = { selected = null }) { Text("Đóng") } })
    }
}

private fun alarmLabel(type: String) = when (type) {
    "PCCC_EMERGENCY" -> "Cảnh báo khẩn cấp"
    "PCCC_WARNING" -> "Cảnh báo nguy cơ"
    "PCCC_FAULT" -> "Lỗi thiết bị"
    "PCCC_DEGRADED" -> "Giảm chất lượng giám sát"
    "PCCC_OFFLINE" -> "Thiết bị mất kết nối"
    else -> "Cảnh báo PCCC"
}
private fun severityLabel(severity: String) = when (severity) {
    "CRITICAL" -> "Khẩn cấp"; "MAJOR" -> "Nặng"; "MINOR" -> "Nhẹ"; else -> "Chưa phân loại"
}
private fun ackLabel(alarm: Alarm) = if (alarm.ack) "Đã tiếp nhận" else "Chưa tiếp nhận"
