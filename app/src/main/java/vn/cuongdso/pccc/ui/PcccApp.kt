package vn.cuongdso.pccc.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import vn.cuongdso.pccc.Dashboard
import vn.cuongdso.pccc.PcccViewModel
import vn.cuongdso.pccc.data.*
import java.text.DateFormat
import java.util.Date

private val tabs = listOf(
    Triple("overview", "Tổng quan", "⌂"),
    Triple("history", "Lịch sử", "▤"),
    Triple("alarms", "Cảnh báo", "⚠"),
    Triple("settings", "Cài đặt", "⚙")
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PcccApp(vm: PcccViewModel) {
    val email by vm.user.collectAsStateWithLifecycle()
    val auth by vm.auth.collectAsStateWithLifecycle()
    val state by vm.dashboard.collectAsStateWithLifecycle()
    val operation by vm.actionState.collectAsStateWithLifecycle()
    val account = email
    if (account == null) {
        Login(auth.first, auth.second, vm::login, vm::restore)
        return
    }
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val tab = tabs.firstOrNull { it.first == route }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(operation.second) {
        operation.second?.let {
            snack.showSnackbar(it, duration = SnackbarDuration.Long)
            vm.dismissMessage()
        }
    }
    var knownActive by remember { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(state.active, state.alarmsKnown) {
        if (state.alarmsKnown) {
            val current = state.active.map { it.id }.toSet()
            val added = knownActive?.let { current - it }.orEmpty()
            knownActive = current
            if (added.isNotEmpty()) snack.showSnackbar("Có ${added.size} cảnh báo mới")
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (route == "overview") "PCCC Mobile" else tab?.second ?: when (route) {
                    "firmware" -> "Cập nhật firmware"
                    "lan" -> "Chẩn đoán LAN"
                    "ble" -> "Thiết lập Wi-Fi"
                    else -> "PCCC"
                }) },
                navigationIcon = {
                    if (tab == null) TextButton(onClick = { nav.popBackStack() }) { Text("‹ Quay lại") }
                },
                actions = {
                    if (route == "overview") {
                        TextButton(onClick = vm::refresh) { Text("Làm mới") }
                    }
                }
            )
        },
        bottomBar = {
            if (tab != null) NavigationBar {
                tabs.forEach { (destination, label, icon) ->
                    NavigationBarItem(
                        selected = destination == route,
                        onClick = {
                            nav.navigate(destination) {
                                popUpTo("overview") { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        icon = { Text(icon, style = MaterialTheme.typography.titleLarge) },
                        label = { Text(label) }
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snack) }
    ) { padding ->
        NavHost(nav, "overview", Modifier.padding(padding)) {
            composable("overview") {
                val device = state.device
                if (device != null) {
                    DeviceScreen(device, state, vm, operation.first != null)
                } else Page {
                    DeviceUnavailable(state, vm::refresh) { nav.navigate("ble") }
                }
            }
            composable("history") {
                val device = state.device
                if (device != null) HistoryScreen(vm, device.id)
                else Page { DeviceUnavailable(state, vm::refresh) { nav.navigate("ble") } }
            }
            composable("alarms") {
                if (state.device != null) AlarmScreen(vm, state, operation.first != null)
                else Page { DeviceUnavailable(state, vm::refresh) { nav.navigate("ble") } }
            }
            composable("settings") {
                Page {
                    Block("Khu vực đun nấu") {
                        Line("Thiết bị ThingsBoard", V1_NAME)
                        Line("Hồ sơ thiết bị", V1_PROFILE)
                        Line("Firmware", state.device?.firmware)
                        Line("Bluetooth", V1_BLE_NAME)
                        Line("Hostname LAN", V1_HOSTNAME)
                    }
                    OutlinedButton(onClick = { nav.navigate("ble") }) { Text("Thiết lập hoặc đổi mạng Wi-Fi") }
                    if (state.device?.hasOta == true) {
                        OutlinedButton(onClick = { nav.navigate("firmware") }) { Text("Cập nhật firmware") }
                    }
                    OutlinedButton(onClick = { nav.navigate("lan") }) { Text("Chẩn đoán qua mạng nội bộ") }
                    Block("Phiên ThingsBoard") {
                        Text(account, style = MaterialTheme.typography.titleMedium)
                        Text("Quản trị viên Tenant • iot.cuongdso.id.vn")
                        Text("Thông báo ngoài ứng dụng được gửi qua Telegram của hệ thống.")
                    }
                    auth.second?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Button(onClick = vm::logout, enabled = !auth.first) { Text("Đăng xuất") }
                }
            }
            composable("firmware") {
                val device = state.device?.takeIf { it.hasOta }
                if (device != null) {
                    FirmwareScreen(vm, device, state, operation.first != null)
                } else Page { DeviceUnavailable(state, vm::refresh) { nav.navigate("ble") } }
            }
            composable("lan") { LanScreen(state.device) }
            composable("ble") { ProvisionScreen(state.device, vm::refresh) }
        }
    }
}

@Composable
private fun Login(busy: Boolean, error: String?, login: (String, String) -> Unit, restore: () -> Unit) {
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val valid = email.trim().contains('@') && password.isNotEmpty() && !busy
    val submit = {
        if (valid) {
            focus.clearFocus()
            login(email, password)
            password = ""
        }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 44.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(Modifier.widthIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.large) {
                    Text("PCCC", Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        style = MaterialTheme.typography.headlineMedium)
                }
                Text("Giám sát an toàn\nkhu vực đun nấu", style = MaterialTheme.typography.displaySmall)
                Text("Đăng nhập bằng tài khoản quản trị ThingsBoard của bạn.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(email, { email = it }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                    label = { Text("Email") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next))
                OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                    label = { Text("Mật khẩu") }, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Button(onClick = submit, enabled = valid, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) {
                    Text("Đăng nhập")
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error != null && !busy) TextButton(onClick = restore) { Text("Thử khôi phục phiên") }
            }
        }
    }
}

@Composable
internal fun Page(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp), content = content)
}

@Composable
internal fun Block(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
internal fun Line(label: String, value: String?) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value ?: "Chưa xác định", Modifier.weight(1f))
    }
}

@Composable
private fun DeviceUnavailable(state: Dashboard, retry: () -> Unit, provision: () -> Unit) {
    when {
        state.loading -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Đang tìm V1 trên ThingsBoard…")
        }
        state.error != null -> Block("Kết nối gián đoạn") {
            Text(state.error)
            TextButton(onClick = retry) { Text("Thử lại") }
        }
        else -> Block("Chưa tìm thấy V1") {
            Text("ThingsBoard chưa trả về thiết bị esp32s3 thuộc hồ sơ PCCC_V1.")
            TextButton(onClick = retry) { Text("Tìm lại V1") }
        }
    }
    OutlinedButton(onClick = provision) { Text("Thiết lập Wi-Fi qua BLE") }
}

internal val Dashboard.connected get() = restAvailable || realtime
internal fun Device.visibleRisk(state: Dashboard) = if (state.connected) risk(state.now) else Risk.UNKNOWN


@Composable
internal fun RiskLabel(risk: Risk) {
    val (symbol, container, foreground) = when (risk) {
        Risk.NORMAL -> Triple("✓", MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
        Risk.SUSPICIOUS, Risk.WARNING -> Triple("!", MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
        Risk.EMERGENCY -> Triple("!", MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
        Risk.UNKNOWN -> Triple("?", MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Surface(shape = MaterialTheme.shapes.small, color = container, contentColor = foreground) {
        Text("$symbol  ${risk.label}", Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
    }
}

internal fun date(time: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(time))
internal fun number(value: String, unit: String): String =
    value.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { "%.2f %s".format(it, unit) } ?: "Chưa xác định"
internal fun connectionLabel(device: Device, state: Dashboard) = when {
    !state.connected -> "Chưa xác định"
    device.online == false -> "Ngoại tuyến"
    device.fresh(state.now) -> "Đang kết nối"
    device.online == true -> "Dữ liệu chưa cập nhật"
    else -> "Chưa xác định"
}
