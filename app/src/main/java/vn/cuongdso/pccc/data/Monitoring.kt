package vn.cuongdso.pccc.data

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

internal data class Reading(val time: Long, val value: String)
internal typealias Readings = Map<String, Reading>
internal const val V1_NAME = "esp32s3"
internal const val V1_PROFILE = "PCCC_V1"
internal const val V1_BLE_NAME = "PCCC-V1-2734"
internal const val V1_HOSTNAME = "pccc-v1-2734.local"

internal fun isV1(name: String, profile: String, zone: String? = null): Boolean =
    name == V1_NAME && profile == V1_PROFILE && (zone == null || zone == "V1")

internal enum class Risk(val label: String) {
    UNKNOWN("Chưa xác định"), NORMAL("Bình thường"), SUSPICIOUS("Đáng chú ý"),
    WARNING("Cảnh báo"), EMERGENCY("Khẩn cấp");

    companion object {
        fun parse(value: String?) = entries.firstOrNull { it.name == value } ?: UNKNOWN
    }
}

internal data class Device(
    val id: String,
    val name: String,
    val profile: String,
    val profileId: String,
    val attributes: Readings,
    val server: Readings = emptyMap(),
    val telemetry: Readings = emptyMap()
) {
    val label: String get() = "Khu vực đun nấu"
    private val v1 get() = isV1(name, profile, attributes["zone_id"]?.value)
    val hasOta get() = v1 && attributes["capabilities"]?.value.orEmpty().split(',')
        .any { it.trim() == "signed_ota" }
    val hasControls get() = v1 && attributes["actuator_rpc_version"]?.value == "1"
    val online get() = server["active"]?.value?.toBooleanStrictOrNull()
    val updated get() = telemetry["risk_level"]?.time
    val firmware get() = value("current_fw_version") ?: attributes["firmware_version"]?.value
    fun value(key: String) = telemetry[key]?.value
    fun fresh(now: Long) = v1 && online == true && updated?.let { now - it in -5_000..90_000 } == true &&
        value("schema_version") == "1"
    fun risk(now: Long): Risk {
        if (!fresh(now)) return Risk.UNKNOWN
        val reported = Risk.parse(value("risk_level"))
        return if (reported == Risk.NORMAL && value("monitoring_status") != "OK") Risk.UNKNOWN else reported
    }
    fun sensor(key: String, quality: String, now: Long): String? {
        val sample = telemetry[key] ?: return null
        val flag = telemetry[quality] ?: return null
        return sample.value.takeIf {
            fresh(now) && flag.value == "VALID" && sample.time == flag.time &&
                now - sample.time in -5_000..90_000
        }
    }
}

internal data class Alarm(
    val id: String, val type: String,
    val severity: String, val time: Long, val ack: Boolean, val cleared: Boolean
)

internal data class TelemetryUpdate(val scope: String, val readings: Readings)
internal data class History(val from: Long, val to: Long, val data: Map<String, List<Reading>>)

internal val liveKeys = listOf(
    "schema_version", "risk_level", "risk_reason", "monitoring_status", "overall_quality",
    "gy906_quality", "temp_object_c", "temp_ambient_c", "temp_rate_cps", "mq2_quality", "gas_detected",
    "flame_quality", "flame_detected", "radar_quality", "presence", "buzzer_mode", "buzzer_output_on",
    "emergency_latched", "ack_eligible", "persistence_health", "relay_applied", "valve_applied",
    "actuator_state_seq", "actuator_feedback", "actuator_command_fault", "valve_close_demand",
    "boot_id", "time_synced", "current_fw_title", "current_fw_version", "fw_state", "fw_error",
    "target_fw_title", "target_fw_version"
).joinToString(",")

private const val CLIENT_KEYS = "zone_id,capabilities,firmware_version,build_id,hardware_model," +
    "device_id,ota_status,actuator_rpc_version,rpc_relay_isolate_enabled,rpc_relay_power_enabled," +
    "rpc_valve_close_enabled,rpc_valve_open_enabled"
private const val SERVER_KEYS = "active,lastActivityTime,lastConnectTime,lastDisconnectTime"

internal class Monitoring(private val board: ThingsBoard) {
    suspend fun device(): Device? {
        val entity = board.pages("api/tenant/devices", mapOf("type" to V1_PROFILE)).singleOrNull {
            isV1(it.optString("name"), it.optString("type"))
        } ?: return null
        val id = entity.getJSONObject("id").getString("id")
        val attributes = attributes(id, "CLIENT_SCOPE", CLIENT_KEYS)
        if (!isV1(entity.getString("name"), entity.getString("type"), attributes["zone_id"]?.value)) return null
        return Device(id, V1_NAME, V1_PROFILE,
            entity.getJSONObject("deviceProfileId").getString("id"), attributes)
    }

    suspend fun snapshot(device: Device): Device = coroutineScope {
        val telemetry = async {
            parseRest(board.get(telemetryPath(device.id), mapOf(
                "keys" to liveKeys, "useStrictDataTypes" to "true"
            )) as JSONObject).mapValues { it.value.maxBy { reading -> reading.time } }
        }
        val server = async { attributes(device.id, "SERVER_SCOPE", SERVER_KEYS) }
        device.copy(server = server.await(), telemetry = telemetry.await())
    }

    private suspend fun attributes(id: String, scope: String, keys: String): Readings =
        (board.get("api/plugins/telemetry/DEVICE/$id/values/attributes/$scope",
            mapOf("keys" to keys)) as JSONArray).objects().mapNotNull { item ->
            val key = item.stringOrNull("key") ?: return@mapNotNull null
            val value = item.stringOrNull("value") ?: return@mapNotNull null
            key to Reading(item.optLong("lastUpdateTs"), value)
        }.toMap()

    suspend fun history(id: String, hours: Int): History {
        val end = System.currentTimeMillis()
        val span = hours * 3_600_000L
        val data = parseRest(board.get(telemetryPath(id), mapOf(
            "keys" to "temp_object_c,temp_ambient_c,temp_rate_cps", "startTs" to (end - span).toString(),
            "endTs" to end.toString(), "limit" to "300", "agg" to "AVG",
            "interval" to (span / 240).toString(), "useStrictDataTypes" to "true"
        )) as JSONObject)
        return History(end - span, end, data)
    }

    suspend fun alarms(device: Device, activeOnly: Boolean): List<Alarm> =
            board.pages("api/alarm/DEVICE/${device.id}", mapOf(
                "searchStatus" to if (activeOnly) "ACTIVE" else "ANY"
            )).mapNotNull { item ->
                val type = item.getString("type")
                if (!type.startsWith("PCCC_")) return@mapNotNull null
                val status = item.optString("status")
                Alarm(item.getJSONObject("id").getString("id"), type,
                    item.getString("severity"), item.optLong("startTs").takeIf { it > 0 }
                        ?: item.getLong("createdTime"),
                    item.optBoolean("acknowledged") || status.endsWith("_ACK"),
                    item.optBoolean("cleared") || status.startsWith("CLEARED"))
            }.sortedByDescending { it.time }

    suspend fun acknowledge(id: String) {
        board.post("api/alarm/$id/ack", replayAfter401 = true)
    }

    fun realtime(device: Device) = callbackFlow<TelemetryUpdate> {
        val subscriptions = listOf("LATEST_TELEMETRY", "SERVER_SCOPE", "CLIENT_SCOPE")
        val timeseries = JSONArray()
        val attributes = JSONArray()
        subscriptions.forEachIndexed { index, scope ->
                val keys = when (scope) {
                    "SERVER_SCOPE" -> SERVER_KEYS
                    "CLIENT_SCOPE" -> CLIENT_KEYS
                    else -> liveKeys
                }
                val target = if (scope == "LATEST_TELEMETRY") timeseries else attributes
                target.put(JSONObject().put("entityType", "DEVICE").put("entityId", device.id)
                    .put("scope", scope).put("keys", keys).put("cmdId", index + 1))
        }
        val socket = board.socket(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(JSONObject().put("tsSubCmds", timeseries).put("attrSubCmds", attributes).toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val message = JSONObject(text)
                    if (message.optInt("errorCode") != 0) {
                        close(IOException())
                        return
                    }
                    val scope = subscriptions.getOrNull(message.optInt("subscriptionId") - 1) ?: return
                    val readings = parseSocket(message.optJSONObject("data") ?: return)
                    trySend(TelemetryUpdate(scope, readings))
                } catch (_: org.json.JSONException) {
                    close(IOException())
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { close() }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, null)
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                close(IOException())
            }
        })
        awaitClose { socket.cancel() }
    }

    private fun telemetryPath(id: String) = "api/plugins/telemetry/DEVICE/$id/values/timeseries"
}

internal fun parseRest(json: JSONObject): Map<String, List<Reading>> =
    json.keys().asSequence().mapNotNull { key ->
        val points = json.optJSONArray(key)?.objects()?.mapNotNull point@{ item ->
            val value = item.stringOrNull("value") ?: return@point null
            val time = item.optLong("ts")
            Reading(time, value).takeIf { time > 0 }
        }.orEmpty().sortedBy { it.time }
        (key to points).takeIf { points.isNotEmpty() }
    }.toMap()

internal fun parseSocket(json: JSONObject): Readings = json.keys().asSequence().mapNotNull { key ->
    val points = json.optJSONArray(key) ?: return@mapNotNull null
    val latest = (0 until points.length()).mapNotNull point@{ index ->
        val point = points.optJSONArray(index) ?: return@point null
        val value = point.opt(1)?.takeUnless { it == JSONObject.NULL }?.toString() ?: return@point null
        val time = point.optLong(0)
        Reading(time, value).takeIf { time > 0 && value.isNotEmpty() }
    }.maxByOrNull { it.time } ?: return@mapNotNull null
    key to latest
}.toMap()

internal fun Readings.merge(incoming: Readings): Readings = this + incoming.filter { (key, reading) ->
    (this[key]?.time ?: Long.MIN_VALUE) <= reading.time
}
