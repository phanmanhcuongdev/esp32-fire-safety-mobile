package vn.cuongdso.pccc

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import vn.cuongdso.pccc.data.*
import java.io.IOException
import java.net.SocketTimeoutException

internal data class Dashboard(
    val device: Device? = null,
    val active: List<Alarm> = emptyList(),
    val alarmsKnown: Boolean = false,
    val loading: Boolean = true,
    val restAvailable: Boolean = false,
    val realtime: Boolean = false,
    val error: String? = null,
    val now: Long = System.currentTimeMillis()
)

internal class PcccViewModel(application: Application) : AndroidViewModel(application) {
    private val connectivity = application.getSystemService(ConnectivityManager::class.java)
    private val board = ThingsBoard(application)
    private val monitor = Monitoring(board)
    private val actions = DeviceActions(board, monitor)
    val user = board.user
    private val mutableAuth = MutableStateFlow<Pair<Boolean, String?>>(true to null)
    val auth = mutableAuth.asStateFlow()
    private val mutableDashboard = MutableStateFlow(Dashboard())
    val dashboard = mutableDashboard.asStateFlow()
    private val mutableAction = MutableStateFlow<Pair<String?, String?>>(null to null)
    val actionState = mutableAction.asStateFlow()
    private var watch: Job? = null
    private var foreground = false
    private var internetAvailable = hasValidatedNetwork()

    init {
        restore()
        viewModelScope.launch {
            user.collect { email ->
                if (email == null) {
                    watch?.cancel()
                    watch = null
                    mutableDashboard.value = Dashboard()
                    mutableAction.value = null to null
                } else if (foreground) {
                    if (internetAvailable) start() else markDisconnected()
                }
            }
        }
        viewModelScope.launch {
            networkAvailability().collect { available ->
                internetAvailable = available
                if (foreground && user.value != null) {
                    if (available) start() else markDisconnected()
                }
            }
        }
    }

    fun restore() = authenticate { board.restore() }

    fun login(email: String, password: String) = authenticate { board.login(email.trim(), password) }

    fun logout() = authenticate { board.logout() }

    private fun authenticate(block: suspend () -> Unit) {
        viewModelScope.launch {
            mutableAuth.value = true to null
            mutableAuth.value = try {
                block()
                false to null
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                false to errorMessage(e)
            }
        }
    }

    fun foreground(active: Boolean) {
        foreground = active
        if (active && user.value != null) {
            if (internetAvailable) start() else markDisconnected()
        }
        if (!active) {
            watch?.cancel()
            watch = null
            mutableDashboard.update { it.copy(restAvailable = false, realtime = false) }
        }
    }

    fun refresh() {
        if (!foreground || user.value == null) return
        if (!internetAvailable) {
            markDisconnected()
            return
        }
        watch?.cancel()
        watch = null
        start()
    }

    private fun markDisconnected() {
        watch?.cancel()
        watch = null
        mutableDashboard.update {
            it.copy(loading = false, restAvailable = false, realtime = false, alarmsKnown = false,
                error = "Điện thoại chưa có kết nối Internet.")
        }
    }

    private fun hasValidatedNetwork(): Boolean =
        connectivity.getNetworkCapabilities(connectivity.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true

    private fun networkAvailability() = callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                trySend(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
            }

            override fun onLost(network: Network) {
                trySend(hasValidatedNetwork())
            }
        }
        connectivity.registerDefaultNetworkCallback(callback)
        trySend(hasValidatedNetwork())
        awaitClose { connectivity.unregisterNetworkCallback(callback) }
    }.distinctUntilChanged()

    private fun start() {
        if (watch?.isActive == true) return
        watch = viewModelScope.launch {
            var socket: Job? = null
            var alarmPoll: Job? = null
            var knownId: String? = null
            var device: Device? = null
            var lastDiscovery = 0L
            try {
                launch {
                    while (isActive) {
                        mutableDashboard.update { it.copy(now = System.currentTimeMillis()) }
                        delay(1_000)
                    }
                }
                while (isActive) {
                    try {
                        val now = System.currentTimeMillis()
                        if (now - lastDiscovery >= 60_000L || device == null) {
                            device = monitor.device()
                            lastDiscovery = now
                        }
                        val target = device
                        val snapshot = target?.let { monitor.snapshot(it) }
                        val changed = knownId != target?.id
                        mutableDashboard.update { old ->
                            val sameDevice = snapshot != null && old.device?.id == snapshot.id
                            old.copy(
                                device = snapshot?.let { latest ->
                                    val previous = old.device?.takeIf { it.id == latest.id }
                                    if (previous == null) latest else latest.copy(
                                        telemetry = previous.telemetry.merge(latest.telemetry),
                                        server = previous.server.merge(latest.server),
                                        attributes = previous.attributes.merge(latest.attributes)
                                    )
                                },
                                active = if (sameDevice) old.active else emptyList(),
                                alarmsKnown = sameDevice && old.alarmsKnown,
                                realtime = sameDevice && old.realtime,
                                loading = false, restAvailable = true, error = null, now = now
                            )
                        }
                        if (changed || socket?.isActive != true) {
                            socket?.cancel()
                            socket = target?.let { launch { realtime(it) } }
                        }
                        if (changed || alarmPoll?.isActive != true) {
                            alarmPoll?.cancel()
                            alarmPoll = target?.let { launch {
                                while (isActive) {
                                    try {
                                        val alarms = monitor.alarms(target, true)
                                        mutableDashboard.update { it.copy(active = alarms, alarmsKnown = true) }
                                    } catch (e: Exception) {
                                        if (e is CancellationException) throw e
                                        mutableDashboard.update { it.copy(alarmsKnown = false) }
                                    }
                                    delay(8_000)
                                }
                            } }
                        }
                        knownId = target?.id
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        mutableDashboard.update {
                            it.copy(loading = false, restAvailable = false, error = errorMessage(e))
                        }
                    }
                    delay(8_000)
                }
            } finally {
                socket?.cancel()
                alarmPoll?.cancel()
            }
        }
    }

    private suspend fun realtime(target: Device) {
        var pause = 1_000L
        while (kotlin.coroutines.coroutineContext.isActive) {
            try {
                monitor.realtime(target).collect { update ->
                    pause = 1_000
                    mutableDashboard.update { state ->
                        val device = state.device
                        if (device?.id != target.id) state else state.copy(realtime = true, device =
                            when (update.scope) {
                                "SERVER_SCOPE" -> device.copy(server = device.server.merge(update.readings))
                                "CLIENT_SCOPE" -> device.copy(attributes = device.attributes.merge(update.readings))
                                else -> device.copy(telemetry = device.telemetry.merge(update.readings))
                            }
                        )
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            } finally {
                mutableDashboard.update { it.copy(realtime = false) }
            }
            delay(pause)
            pause = (pause * 2).coerceAtMost(30_000)
        }
    }

    suspend fun history(id: String, hours: Int): History = monitor.history(id, hours)
    suspend fun allAlarms() = dashboard.value.device?.let { monitor.alarms(it, false) }.orEmpty()
    suspend fun packages(device: Device) = actions.firmwarePackages(device)
    fun acknowledge(alarm: Alarm, completed: () -> Unit) = operation(alarm.id) {
        monitor.acknowledge(alarm.id)
        completed()
        "Đã xác nhận tiếp nhận trên ThingsBoard"
    }

    fun control(device: Device, action: Action) = operation(device.id) {
        when (actions.control(device, action)) {
            "NO_CHANGE" -> "Firmware báo đầu ra đã ở trạng thái yêu cầu"
            else -> "Firmware đã chấp nhận và áp dụng lệnh lên đầu ra"
        }
    }

    fun updateFirmware(device: Device, pkg: FirmwarePackage, completed: () -> Unit) = operation(device.id) {
        actions.assignFirmware(device, pkg)
        completed()
        "Đã gán gói cập nhật cho thiết bị"
    }

    private fun operation(key: String, block: suspend () -> String) {
        if (mutableAction.value.first != null) return
        mutableAction.value = key to null
        viewModelScope.launch {
            val result = try {
                block()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                errorMessage(e)
            }
            if (user.value != null) {
                mutableAction.value = null to result
                refresh()
            }
        }
    }

    fun dismissMessage() { mutableAction.update { it.first to null } }
}

internal fun errorMessage(e: Exception): String = when (e) {
    is BoardError -> when (e.status) {
        401 -> "Thông tin đăng nhập không đúng hoặc phiên đã hết hạn."
        403 -> "Tài khoản chưa có quyền thực hiện thao tác này."
        408, 504 -> "Hết thời gian chờ. Chưa xác định kết quả trên thiết bị."
        else -> "ThingsBoard trả về lỗi HTTP ${e.status}."
    }
    is ActionRejected -> when (e.code) {
        "LOCAL_SAFETY", "EMERGENCY_ACTIVE", "SENSOR_NOT_READY", "PERSISTENCE_NOT_READY",
        "RISK_BLOCKED", "VALVE_INTERLOCK", "CONTROL_DISABLED", "BUSY" -> "Thao tác bị khóa bởi điều kiện bảo vệ."
        "STATE_CHANGED", "BOOT_MISMATCH" -> "Trạng thái thiết bị đã thay đổi. Hãy kiểm tra lại trước khi gửi lệnh."
        "CLOCK_UNSYNCED", "EXPIRED" -> "Thiết bị chưa đồng bộ giờ hoặc lệnh đã hết hạn."
        "UNCONFIRMED" -> "Chưa xác định được kết quả. Đang đồng bộ dữ liệu thiết bị."
        "PACKAGE_CHANGED" -> "Gói firmware không còn phù hợp với thiết bị."
        else -> "Thiết bị chưa chấp nhận yêu cầu."
    }
    is SocketTimeoutException -> "Hết thời gian chờ phản hồi. Nếu vừa gửi lệnh điều khiển, kết quả trên thiết bị chưa xác định; hãy đồng bộ lại trước khi thao tác tiếp."
    is IOException -> "Không thể kết nối. Nếu vừa gửi lệnh điều khiển, kết quả trên thiết bị chưa xác định; kiểm tra trạng thái thiết bị trước khi thao tác tiếp."
    else -> "Không thể xử lý dữ liệu. Hãy thử lại."
}
