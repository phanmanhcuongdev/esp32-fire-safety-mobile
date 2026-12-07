package vn.cuongdso.pccc.data

import android.os.SystemClock
import org.json.JSONObject
import java.util.UUID

internal enum class Action(val label: String, val target: String, val flag: String, val relay: Boolean) {
    ISOLATE("Ngắt relay", "ISOLATE", "rpc_relay_isolate_enabled", true),
    POWER("Cấp lại relay", "POWER", "rpc_relay_power_enabled", true),
    CLOSE("Đóng van mô phỏng", "CLOSED", "rpc_valve_close_enabled", false),
    OPEN("Mở van mô phỏng", "OPEN", "rpc_valve_open_enabled", false);

    val increasesRisk get() = this == POWER || this == OPEN
}

internal val otaBusy = setOf("QUEUED", "INITIATED", "DOWNLOADING", "DOWNLOADED", "VERIFIED", "UPDATING")

internal fun Device.canControl(action: Action, now: Long): Boolean =
    hasControls && attributes[action.flag]?.value == "true" && fresh(now) &&
        value("monitoring_status") == "OK" && value("emergency_latched") == "false" &&
        value("persistence_health") == "1" && value("time_synced") == "true" &&
        value("actuator_command_fault") == "false" &&
        value("fw_state") !in otaBusy && risk(now) == Risk.NORMAL &&
        (!action.increasesRisk || (risk(now) == Risk.NORMAL && value("valve_close_demand") == "false")) &&
        (action != Action.POWER || value("relay_applied") == "ISOLATE")

internal class ActionRejected(val code: String) : Exception()

internal data class FirmwarePackage(val id: String, val title: String, val version: String)

internal class DeviceActions(private val board: ThingsBoard, private val monitor: Monitoring) {
    suspend fun control(device: Device, action: Action): String {
        val fresh = monitor.snapshot(device)
        if (!fresh.canControl(action, System.currentTimeMillis())) throw ActionRejected("LOCAL_SAFETY")
        val preflight = rpc(device, "pcccGetActuatorState", JSONObject(), replayAfter401 = true)
        val received = SystemClock.elapsedRealtime()
        if (preflight.optString("code") != "STATE") throw ActionRejected(preflight.optString("code"))
        val state = preflight.optJSONObject("state") ?: throw ActionRejected("STATE_NOT_READY")
        val boot = state.optString("bootId")
        val sequence = state.optLong("stateSeq", -1)
        if (!boot.matches(Regex("[a-f0-9]{32}")) || sequence < 0 ||
            boot != fresh.value("boot_id") || sequence != fresh.value("actuator_state_seq")?.toLongOrNull()
        ) throw ActionRejected("STATE_CHANGED")
        if (!state.has("emergencyLatched") || state.optBoolean("emergencyLatched", true) ||
            state.optString("riskLevel") != "NORMAL" || state.optString("monitoringStatus") != "OK" ||
            action.increasesRisk && (state.optString("riskLevel") != "NORMAL" ||
                state.optBoolean("valveCloseDemand", true)) ||
            action == Action.POWER && state.optString("relayApplied") != "ISOLATE"
        ) throw ActionRejected("LOCAL_SAFETY")
        val deviceTime = preflight.optLong("atMs")
        if (deviceTime < 1_000_000_000_000L) throw ActionRejected("CLOCK_UNSYNCED")
        val issued = deviceTime + (SystemClock.elapsedRealtime() - received)
        val commandId = UUID.randomUUID().toString()
        val params = JSONObject().put("commandId", commandId).put("expectedBootId", boot)
            .put("expectedStateSeq", sequence).put("issuedAtMs", issued)
            .put("expiresAtMs", issued + 3_000L).put("target", action.target)
        val result = rpc(device, if (action.relay) "pcccSetRelay" else "pcccSetValve", params)
        if (result.optString("commandId") != commandId) throw ActionRejected("UNCONFIRMED")
        val code = result.optString("code")
        if (code !in setOf("APPLIED", "NO_CHANGE")) throw ActionRejected(code)
        val reported = result.optJSONObject("state")
        val output = if (action.relay) "relayApplied" else "valveApplied"
        if (reported?.optString(output) != action.target) throw ActionRejected("UNCONFIRMED")
        return code
    }

    private suspend fun rpc(
        device: Device, method: String, params: JSONObject, replayAfter401: Boolean = false
    ): JSONObject {
        val result = board.post("api/rpc/twoway/${device.id}",
            JSONObject().put("method", method).put("params", params).put("timeout", 5000), replayAfter401)
        return when (result) {
            is JSONObject -> result
            is String -> JSONObject(result)
            else -> throw ActionRejected("UNCONFIRMED")
        }
    }

    suspend fun firmwarePackages(device: Device): List<FirmwarePackage> {
        if (!device.hasOta) return emptyList()
        val title = device.value("current_fw_title") ?: return emptyList()
        return board.pages("api/otaPackages/${device.profileId}/FIRMWARE").mapNotNull { item ->
            if (item.optJSONObject("deviceProfileId")?.optString("id") != device.profileId ||
                item.optString("type") != "FIRMWARE" || item.optString("title") != title ||
                item.optLong("dataSize") <= 0L ||
                item.optString("checksumAlgorithm") !in setOf("SHA256", "SHA-256") ||
                !item.optString("checksum").removePrefix("0x").matches(Regex("[a-fA-F0-9]{64}"))
            ) return@mapNotNull null
            val version = item.optString("version")
            if (!newerVersion(device.firmware, version)) return@mapNotNull null
            val id = item.optJSONObject("id")?.stringOrNull("id") ?: return@mapNotNull null
            FirmwarePackage(id, title, version)
        }
    }

    suspend fun assignFirmware(device: Device, pkg: FirmwarePackage) {
        val current = monitor.snapshot(device)
        val now = System.currentTimeMillis()
        if (!current.hasOta || current.risk(now) != Risk.NORMAL ||
            current.value("monitoring_status") != "OK" || current.value("emergency_latched") != "false" ||
            current.value("persistence_health") != "1" || current.value("fw_state") in otaBusy
        ) throw ActionRejected("LOCAL_SAFETY")
        if (firmwarePackages(current).none { it == pkg }) throw ActionRejected("PACKAGE_CHANGED")
        val entity = board.get("api/device/${device.id}") as JSONObject
        if (entity.getJSONObject("id").getString("id") != device.id ||
            entity.getJSONObject("deviceProfileId").getString("id") != device.profileId
        ) throw ActionRejected("STATE_CHANGED")
        entity.put("firmwareId", JSONObject().put("entityType", "OTA_PACKAGE").put("id", pkg.id))
        board.post("api/device", entity)
    }
}

internal fun newerVersion(current: String?, candidate: String): Boolean {
    fun parse(value: String?): List<Int>? {
        if (value == null || !value.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+"))) return null
        return value.split('.').map { it.toIntOrNull() ?: return null }
    }
    val before = parse(current) ?: return false
    val after = parse(candidate) ?: return false
    return (after.zip(before).firstOrNull { (a, b) -> a != b }?.let { (a, b) -> a > b }) == true
}
