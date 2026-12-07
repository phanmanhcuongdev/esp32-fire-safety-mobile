package vn.cuongdso.pccc.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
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
import com.espressif.provisioning.DeviceConnectionEvent
import com.espressif.provisioning.ESPConstants
import com.espressif.provisioning.ESPDevice
import com.espressif.provisioning.WiFiAccessPoint
import com.espressif.provisioning.listeners.ProvisionListener
import com.espressif.provisioning.listeners.WiFiScanListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ExecutorService
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import org.json.JSONObject
import vn.cuongdso.pccc.data.Device
import vn.cuongdso.pccc.data.V1_BLE_NAME
import vn.cuongdso.pccc.data.hardwareIdentity

private const val provisioningUuid = "1775244d-6b43-439b-877c-060f2d9bed07"

internal class ProvisionConnection(private val listener: (Short) -> Unit) {
    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onConnection(event: DeviceConnectionEvent) = listener(event.eventType)
}

private fun releaseEspDevice(target: ESPDevice, interruptSdk: Boolean, onReleased: () -> Unit) {
    Thread({
        runCatching {
            // Espressif 2.4.4 keeps a private single-thread dispatcher per BLE transport.
            // Interrupt it before closing GATT so a pending Semaphore.acquire() can exit.
            val transportField = target.javaClass.getDeclaredField("transport").apply { isAccessible = true }
            val transport = transportField.get(target)
            val dispatcherField = transport.javaClass.getDeclaredField("dispatcherThreadPool").apply { isAccessible = true }
            val dispatcher = dispatcherField.get(transport) as? ExecutorService
            if (interruptSdk) dispatcher?.shutdownNow() else dispatcher?.shutdown()
        }
        runCatching { target.disconnectDevice() }
        onReleased()
    }, "pccc-ble-cleanup").apply { isDaemon = true }.start()
}

@SuppressLint("MissingPermission")
@Composable
internal fun ProvisionScreen(device: Device?, refresh: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val bluetooth = remember { app.getSystemService(BluetoothManager::class.java)?.adapter }
    val candidates = remember { mutableStateMapOf<String, BluetoothDevice>() }
    var selected by remember { mutableStateOf<String?>(null) }
    var esp by remember { mutableStateOf<ESPDevice?>(null) }
    var connected by remember { mutableStateOf(false) }
    var scan by remember { mutableStateOf<ScanCallback?>(null) }
    var scanUntil by remember { mutableLongStateOf(0) }
    var deadline by remember { mutableLongStateOf(0) }
    var remaining by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var networks by remember { mutableStateOf(emptyList<String>()) }
    var ssid by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var connecting by remember { mutableStateOf(false) }
    var wifiScanning by remember { mutableStateOf(false) }
    var connectedWifiAt by remember { mutableLongStateOf(0) }
    var disposed by remember { mutableStateOf(false) }
    var operationJob by remember { mutableStateOf<Job?>(null) }
    var releasing by remember { mutableStateOf(false) }
    val prefix = device?.hardwareIdentity()?.takeLast(4)?.uppercase()

    fun stopScan() {
        val callback = scan
        scan = null
        if (callback != null) runCatching { bluetooth?.bluetoothLeScanner?.stopScan(callback) }
    }

    fun stop(cancelOperation: Boolean = true, interruptSdk: Boolean = true) {
        if (cancelOperation) {
            operationJob?.cancel()
            operationJob = null
        }
        stopScan()
        val target = esp
        esp = null
        if (target != null) {
            releasing = true
            releaseEspDevice(target, interruptSdk) {
                mainHandler.post { if (!disposed) releasing = false }
            }
        }
        connected = false
        connecting = false
        wifiScanning = false
        sending = false
        password = ""
        deadline = 0
    }

    val subscriber = remember {
        ProvisionConnection { event ->
            val target = esp
            if (target != null) when (event) {
                ESPConstants.EVENT_DEVICE_CONNECTED -> {
                    connecting = false
                    val version = runCatching { JSONObject(target.versionInfo).getJSONObject("prov") }.getOrNull()
                    if (!target.deviceCapabilities.orEmpty().contains("no_pop") ||
                        version == null || version.has("sec_ver") && version.optInt("sec_ver", -1) != 1
                    ) {
                        stop()
                        message = "Thiết bị không báo chế độ Security 1 không PoP theo cấu hình V1."
                    } else {
                        connected = true
                        message = "Đã kết nối Bluetooth. Chọn hoặc nhập mạng Wi-Fi 2,4 GHz."
                    }
                }
                ESPConstants.EVENT_DEVICE_CONNECTION_FAILED, ESPConstants.EVENT_DEVICE_DISCONNECTED -> {
                    if (connectedWifiAt == 0L) {
                        stop()
                        message = "Mất kết nối Bluetooth. Nếu đã gửi cấu hình, hãy kiểm tra thiết bị hoặc chờ phục hồi mạng cũ."
                    }
                }
            }
        }
    }
    DisposableEffect(Unit) {
        EventBus.getDefault().register(subscriber)
        onDispose {
            disposed = true
            EventBus.getDefault().unregister(subscriber)
            stop()
        }
    }

    LaunchedEffect(deadline) {
        while (deadline > 0) {
            remaining = ((deadline - SystemClock.elapsedRealtime() + 999) / 1_000L).toInt()
            if (remaining <= 0) {
                stop()
                candidates.clear()
                message = "Đã hết thời gian thiết lập. Giữ BOOT 5 giây để bắt đầu lại."
                break
            }
            delay(500)
        }
    }
    LaunchedEffect(scanUntil, scan) {
        if (scan != null) {
            delay((scanUntil - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            stopScan()
            if (candidates.isEmpty()) message = "Không tìm thấy V1. Kiểm tra nguồn và giữ BOOT 5 giây rồi thử lại."
        }
    }
    LaunchedEffect(connecting) {
        if (connecting) {
            delay(15_000)
            stop()
            message = "Hết thời gian kết nối Bluetooth. Hãy quét lại."
        }
    }
    val permissions = if (Build.VERSION.SDK_INT >= 31) {
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    val beginScan: () -> Unit = begin@{
        if (releasing) {
            message = "Đang đóng phiên Bluetooth trước đó. Hãy thử quét lại sau giây lát."
            return@begin
        }
        val adapter = bluetooth
        if (adapter?.isEnabled != true) {
            message = "Hãy bật Bluetooth trên điện thoại."
            return@begin
        }
        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            message = "Không thể dùng chức năng quét Bluetooth."
            return@begin
        }
        stop()
        candidates.clear()
        selected = null
        connectedWifiAt = 0
        networks = emptyList()
        deadline = SystemClock.elapsedRealtime() + 180_000L
        scanUntil = SystemClock.elapsedRealtime() + 12_000L
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (scan !== this) return
                val name = result.scanRecord?.deviceName ?: result.device.name ?: return
                if (name == V1_BLE_NAME) {
                    candidates[name] = result.device
                }
            }
            override fun onScanFailed(errorCode: Int) {
                if (scan !== this) return
                stop()
                message = "Không thể quét Bluetooth. Hãy bật Bluetooth và thử lại."
            }
        }
        scan = callback
        message = "Đang quét thiết bị V1 ở gần…"
        try {
            scanner.startScan(listOf(ScanFilter.Builder()
                .setServiceUuid(ParcelUuid.fromString(provisioningUuid)).build()),
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
        } catch (_: SecurityException) {
            stop()
            message = "Ứng dụng chưa có quyền quét Bluetooth."
        }
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (permissions.all { name -> ContextCompat.checkSelfPermission(context, name) == PackageManager.PERMISSION_GRANTED }) {
            beginScan()
        } else message = "Cần cấp quyền Bluetooth để tìm và kết nối với thiết bị V1."
    }

    Page {
        if (connectedWifiAt == 0L) Block("Chuẩn bị thiết bị V1") {
            Text("Cấp nguồn cho $V1_BLE_NAME. Sau khi thiết bị đã chạy, giữ nút BOOT trong 5 giây rồi thả.")
            Text("Thiết bị mở phiên thiết lập tối đa 180 giây. Dùng mạng Wi-Fi 2,4 GHz.")
            if (!connected && !connecting) OutlinedButton(onClick = {
                if (permissions.all { name -> ContextCompat.checkSelfPermission(context, name) == PackageManager.PERMISSION_GRANTED }) {
                    beginScan()
                } else request.launch(permissions)
            }, enabled = scan == null && !releasing) { Text("Quét thiết bị Bluetooth") }
        }
        if (deadline > 0) Text("Thời gian thao tác còn khoảng ${remaining.coerceAtLeast(0)} giây")
        if (scan != null || connecting || sending || wifiScanning) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (!connected && !connecting && connectedWifiAt == 0L) {
            candidates.toSortedMap().forEach { (name, ble) ->
                OutlinedButton(enabled = deadline > 0, modifier = Modifier.fillMaxWidth(), onClick = {
                    stopScan()
                    selected = name
                    connecting = true
                    message = "Đang kết nối $name…"
                    val target = ESPDevice(app, ESPConstants.TransportType.TRANSPORT_BLE,
                        ESPConstants.SecurityType.SECURITY_1)
                    esp = target
                    scope.launch {
                        try {
                            runBleBlockingCall(10_000) {
                                target.setProofOfPossession("")
                                target.connectBLEDevice(ble, provisioningUuid)
                            }
                        } catch (e: CancellationException) {
                            if (esp === target && !disposed) {
                                stop(cancelOperation = false)
                                message = if (e is TimeoutCancellationException) {
                                    "Hết thời gian bắt đầu kết nối Bluetooth. Hãy quét lại."
                                } else "Đã hủy kết nối Bluetooth. Hãy quét lại."
                            }
                            if (e !is TimeoutCancellationException) throw e
                        } catch (_: Exception) {
                            if (esp === target && !disposed) {
                                stop(cancelOperation = false)
                                message = "Không thể kết nối với thiết bị đã chọn. Hãy quét lại."
                            }
                        }
                    }
                }) { Text(name) }
            }
        }
        if (connected && connectedWifiAt == 0L) Block("Mạng Wi-Fi cho $selected") {
            if (!sending) OutlinedButton(onClick = {
                val target = esp ?: return@OutlinedButton
                wifiScanning = true
                message = "Đang quét mạng Wi-Fi từ thiết bị…"
                    val job = scope.launch {
                        val self = currentCoroutineContext()[Job]
                    val result = CompletableDeferred<List<String>>()
                    try {
                        runBleBlockingCall(10_000) {
                            target.scanNetworks(object : WiFiScanListener {
                                override fun onWifiListReceived(wifiList: ArrayList<WiFiAccessPoint>) {
                                    result.complete(wifiList.map { it.wifiName }.filter { it.isNotBlank() }.distinct())
                                }
                                override fun onWiFiScanFailed(e: Exception) {
                                    result.completeExceptionally(e)
                                }
                            })
                        }
                        val found = withTimeout(25_000) { result.await() }
                        if (esp === target && !disposed) {
                            networks = found
                            message = if (found.isEmpty()) "Không thấy mạng. Bạn có thể nhập SSID thủ công." else null
                        }
                    } catch (e: CancellationException) {
                        if (esp === target && !disposed) {
                            stop(cancelOperation = false, interruptSdk = false)
                            message = if (e is TimeoutCancellationException) {
                                "Quét Wi-Fi quá thời gian. Phiên Bluetooth đã đóng; hãy kết nối lại rồi thử lại."
                            } else "Đã hủy quét Wi-Fi. Phiên Bluetooth đã đóng. Hãy quét lại thiết bị."
                        }
                        if (e !is TimeoutCancellationException) throw e
                    } catch (_: Exception) {
                        if (esp === target && !disposed) {
                            stop(cancelOperation = false)
                            message = "Không quét được Wi-Fi. Phiên Bluetooth đã đóng; hãy kết nối lại hoặc nhập SSID thủ công."
                        }
                    } finally {
                        if (esp === target && !disposed) wifiScanning = false
                        if (operationJob === self) operationJob = null
                    }
                }
                    operationJob = job
            }, enabled = !wifiScanning) { Text("Quét Wi-Fi từ thiết bị") }
            if (!sending) networks.take(15).forEach { network ->
                TextButton(onClick = { ssid = network }) { Text(network) }
            }
            OutlinedTextField(ssid, { ssid = it }, Modifier.fillMaxWidth(), enabled = !sending,
                singleLine = true, label = { Text("Tên mạng (SSID)") })
            OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), enabled = !sending,
                singleLine = true, label = { Text("Mật khẩu Wi-Fi") }, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            Button(enabled = !sending && !wifiScanning && ssid.toByteArray().size in 1..32 && remaining > 0, onClick = {
                val target = esp ?: return@Button
                sending = true
                message = "Đang gửi cấu hình Wi-Fi…"
                val secret = password
                password = ""
                val job = scope.launch {
                    val self = currentCoroutineContext()[Job]
                    val completed = CompletableDeferred<Unit>()
                    val listener = object : ProvisionListener {
                    fun update(text: String) {
                        mainHandler.post { if (esp === target && !disposed) message = text }
                    }
                    fun failed(text: String) {
                        completed.completeExceptionally(IllegalStateException(text))
                    }

                    override fun createSessionFailed(e: Exception) = failed("Không thể mở phiên bảo mật.")
                    override fun wifiConfigSent() = update("Thiết bị đã nhận cấu hình.")
                    override fun wifiConfigFailed(e: Exception) = failed("Thiết bị chưa nhận cấu hình.")
                    override fun wifiConfigApplied() = update("Thiết bị đang thử kết nối Wi-Fi.")
                    override fun wifiConfigApplyFailed(e: Exception) = failed("Không áp dụng được cấu hình.")
                    override fun provisioningFailedFromDevice(reason: ESPConstants.ProvisionFailureReason) =
                        failed(when (reason.name) {
                            "AUTH_FAILED" -> "Xác thực Wi-Fi thất bại. Kiểm tra mật khẩu."
                            "NETWORK_NOT_FOUND" -> "Thiết bị không tìm thấy mạng Wi-Fi."
                            else -> "Thiết bị không kết nối được với mạng Wi-Fi."
                        })
                    override fun deviceProvisioningSuccess() {
                        completed.complete(Unit)
                    }
                    override fun onProvisioningFailed(e: Exception) = failed("Chưa xác nhận được kết nối Wi-Fi.")
                    }
                    try {
                        runBleBlockingCall(10_000) { target.provision(ssid, secret, listener) }
                        val timeout = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L)
                        withTimeout(timeout) { completed.await() }
                        if (esp === target && !disposed) {
                            connectedWifiAt = System.currentTimeMillis()
                            stop(cancelOperation = false)
                            message = "Thiết bị báo đã kết nối Wi-Fi."
                            refresh()
                        }
                    } catch (e: CancellationException) {
                        if (esp === target && !disposed) {
                            stop(cancelOperation = false)
                            message = if (e is TimeoutCancellationException) {
                                "Hết thời gian chờ thiết bị. Phiên Bluetooth đã đóng. Thiết bị sẽ khôi phục mạng cũ nếu đổi mạng không thành công."
                            } else "Đã hủy thiết lập. Phiên Bluetooth đã đóng; nếu đã gửi cấu hình, hãy kiểm tra thiết bị hoặc chờ phục hồi mạng cũ."
                        }
                        if (e !is TimeoutCancellationException) throw e
                    } catch (e: Exception) {
                        if (esp === target && !disposed) {
                            stop(cancelOperation = false)
                            message = "Không thể hoàn tất thiết lập Wi-Fi. Phiên Bluetooth đã đóng; thiết bị sẽ khôi phục mạng cũ nếu lần đổi mạng không thành công."
                        }
                    } finally {
                        if (esp === target && !disposed) sending = false
                        if (operationJob === self) operationJob = null
                    }
                }
                    operationJob = job
            }) { Text("Gửi cấu hình Wi-Fi") }
        }
        message?.let { Text(it) }
        if (connectedWifiAt > 0L) {
            val newActivity = device?.server?.get("lastActivityTime")?.value?.toLongOrNull()
                ?.let { it >= connectedWifiAt } == true
            val verified = prefix != null && selected?.endsWith(prefix) == true && device.online == true && newActivity
            Text(if (verified) "ThingsBoard đã nhận hoạt động mới từ thiết bị đã chọn."
                else "Wi-Fi đã được cấu hình. Chưa xác minh được kết nối ThingsBoard của đúng thiết bị.")
            if (!verified) TextButton(onClick = refresh) { Text("Kiểm tra ThingsBoard") }
        }
        if (deadline > 0) TextButton(onClick = {
            stop()
            candidates.clear()
            message = "Đã hủy phiên trên điện thoại. Nếu thiết bị chưa kết nối mạng mới, hãy chờ firmware phục hồi mạng cũ."
        }) { Text("Hủy thiết lập") }
    }
}
