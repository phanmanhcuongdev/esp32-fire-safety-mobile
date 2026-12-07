package vn.cuongdso.pccc.ui

import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vn.cuongdso.pccc.data.*
import vn.cuongdso.pccc.errorMessage
import java.io.IOException
import javax.net.ssl.SSLException

@Composable
internal fun LanScreen(device: Device?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val diagnostics = remember { LanDiagnostics(context.applicationContext) }
    var node by remember { mutableStateOf<LanNode?>(null) }
    var cert by remember { mutableStateOf<ByteArray?>(null) }
    var token by remember { mutableStateOf("") }
    var report by remember { mutableStateOf<LanReport?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val discover: () -> Unit = {
        busy = true
        node = null
        report = null
        message = null
        scope.launch {
            load { diagnostics.discover(device?.hardwareIdentity()) }.fold(
                onSuccess = {
                    node = it
                    if (it == null) message = "Chưa tìm thấy thiết bị phù hợp trên mạng nội bộ."
                },
                onFailure = { message = "Không thể quét mạng nội bộ." }
            )
            busy = false
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) discover() else message = "Cần cấp quyền mạng nội bộ để tìm thiết bị."
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            load {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        val data = ByteArray(65_537)
                        var size = 0
                        while (size < data.size) {
                            val count = input.read(data, size, data.size - size)
                            if (count < 0) break
                            size += count
                        }
                        require(size in 1..65_536)
                        data.copyOf(size)
                    } ?: throw IOException()
                }
            }.fold(onSuccess = { cert = it; message = "Đã chọn tệp chứng chỉ." },
                onFailure = { cert = null; message = "Không thể đọc tệp chứng chỉ." })
        }
    }
    Page {
        Block("Kết nối mạng nội bộ") {
            Text("Kết nối điện thoại và V1 vào cùng mạng Wi-Fi.")
            Line("Thiết bị phát hiện được", node?.id)
            OutlinedButton(onClick = {
                val name = "android.permission.ACCESS_LOCAL_NETWORK"
                if (Build.VERSION.SDK_INT >= 37 &&
                    ContextCompat.checkSelfPermission(context, name) != PackageManager.PERMISSION_GRANTED
                ) permission.launch(name) else discover()
            }, enabled = !busy) { Text("Tìm thiết bị V1") }
        }
        if (node != null) Block("Xác thực HTTPS nội bộ") {
            Text("Chọn chứng chỉ máy chủ hoặc CA đã xác nhận cho pccc-v1.lan và nhập token vai trò đọc.")
            OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !busy) {
                Text(if (cert == null) "Chọn chứng chỉ" else "Đổi chứng chỉ")
            }
            OutlinedTextField(token, { token = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Token đọc LAN") }, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            Button(onClick = {
                val target = node ?: return@Button
                val trust = cert ?: return@Button
                val read = token.trim()
                busy = true
                report = null
                message = null
                scope.launch {
                    load { diagnostics.report(target, trust, read) }.fold(
                        onSuccess = { report = it; message = "Đã kết nối qua HTTPS." },
                        onFailure = {
                            message = when (it) {
                                is SSLException, is java.security.GeneralSecurityException ->
                                    "Không xác minh được chứng chỉ hoặc tên máy chủ pccc-v1.lan."
                                else -> errorMessage(it as Exception)
                            }
                        }
                    )
                    busy = false
                }
            }, enabled = !busy && cert != null && token.trim().matches(Regex("[a-fA-F0-9]{64}"))) {
                Text("Đọc chẩn đoán")
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        message?.let { Text(it) }
        report?.let { result ->
            Block("Phiên bản và trạng thái") {
                Line("Phiên bản", result.device.stringOrNull("version"))
                Line("Mã build", result.device.stringOrNull("build_id"))
                Line("Thời gian chạy", result.device.stringOrNull("uptime_s")?.let { "$it giây" })
                Line("Heap trống", result.device.stringOrNull("free_heap")?.let { "$it byte" })
                Line("PSRAM trống", result.device.stringOrNull("psram_free")?.let { "$it byte" })
                Line("Tín hiệu Wi-Fi", result.health.stringOrNull("rssi")?.let { "$it dBm" })
                Line("Tuổi mẫu", result.health.stringOrNull("sample_age_ms")?.let { "$it ms" })
            }
            Block("Tiến trình OTA do thiết bị báo") {
                Line("Trạng thái", otaLabel(result.ota.stringOrNull("state")))
                if (result.ota.optBoolean("busy")) {
                    Line("Tiến độ", result.ota.stringOrNull("progress_pct")?.let { "$it %" })
                }
                result.ota.stringOrNull("last_error")?.let { Line("Lỗi gần nhất", it) }
            }
            Block("Nhật ký chẩn đoán") {
                Line("Số mục", result.events.length().toString())
                (result.events.length() - 1 downTo 0).take(15).forEach { index ->
                    val event = result.events.optJSONObject(index)
                    if (event != null) Line(event.optString("event", "Sự kiện thiết bị"), "Mã ${event.optInt("code")} · ${event.optLong("uptime_ms")} ms")
                }
            }
            Block("Ngoại vi") {
                result.peripherals.keys().asSequence().sorted().toList().forEach { key ->
                    Line(key, result.peripherals.stringOrNull(key))
                }
            }
        }
    }
}
