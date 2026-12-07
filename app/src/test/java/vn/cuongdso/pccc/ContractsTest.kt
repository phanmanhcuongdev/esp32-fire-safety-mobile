package vn.cuongdso.pccc

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import vn.cuongdso.pccc.data.*

class ContractsTest {
    private val time = 1_796_568_695_289L

    @Test
    fun restAndSocketHandleNumbersStringsAndOutOfOrderSamples() {
        val rest = parseRest(JSONObject("""{"temp_object_c":[
          {"ts":${time + 1000},"value":33.2},{"ts":$time,"value":"28.77"}
        ],"missing":[{"ts":$time,"value":null}]}"""))
        val ws = parseSocket(JSONObject("""{"temp_object_c":[[$time,"20.5"],[${time + 1000},33.2]]}"""))
        assertEquals(listOf("28.77", "33.2"), rest.getValue("temp_object_c").map { it.value })
        assertFalse(rest.containsKey("missing"))
        assertEquals(rest.getValue("temp_object_c").last(), ws.getValue("temp_object_c"))
        assertEquals(ws, ws.merge(mapOf("temp_object_c" to Reading(time, "20.5"))))
    }

    @Test
    fun freshTemperatureRequiresContemporaneousValidQuality() {
        val device = device()
        assertEquals("28.77", device.sensor("temp_object_c", "gy906_quality", time + 10))
        assertNull(device.copy(telemetry = device.telemetry + ("gy906_quality" to Reading(
            time + 5, "INVALID"
        ))).sensor("temp_object_c", "gy906_quality", time + 10))
        assertNull(device.copy(telemetry = device.telemetry + ("gy906_quality" to Reading(
            time + 5, "VALID"
        ))).sensor("temp_object_c", "gy906_quality", time + 10))
        assertEquals(Risk.UNKNOWN, device.risk(time + 91_000))
        assertEquals(Risk.UNKNOWN, device.copy(server = emptyMap()).risk(time + 10))
    }

    @Test
    fun discoveryRequiresExactV1NameAndProfileAndRejectsConflictingMetadata() {
        assertTrue(isV1(V1_NAME, V1_PROFILE))
        assertTrue(isV1(V1_NAME, V1_PROFILE, "V1"))
        assertFalse(isV1("esp32s3-spare", V1_PROFILE, "V1"))
        assertFalse(isV1(V1_NAME, "default", "V1"))
        assertFalse(isV1(V1_NAME, V1_PROFILE, "unknown"))
    }

    @Test
    fun controlsUseCapabilityAndConservativeSafetyState() {
        val v1 = device()
        assertTrue(v1.canControl(Action.POWER, time))
        assertFalse(v1.withValue("relay_applied", "POWER").canControl(Action.POWER, time))
        assertTrue(v1.withValue("relay_applied", "ISOLATE").canControl(Action.POWER, time))
        assertFalse(v1.copy(name = "esp32s3-spare").canControl(Action.POWER, time))
        assertFalse(v1.copy(profile = "default").canControl(Action.POWER, time))
        assertFalse(v1.copy(attributes = v1.attributes - Action.POWER.flag).canControl(Action.POWER, time))
        assertFalse(v1.copy(telemetry = v1.telemetry - "persistence_health").canControl(Action.POWER, time))
        assertFalse(v1.withValue("fw_state", "UPDATING").canControl(Action.ISOLATE, time))
        assertFalse(v1.withValue("emergency_latched", "true").canControl(Action.ISOLATE, time))
        assertFalse(v1.withValue("valve_close_demand", "true").canControl(Action.OPEN, time))
        assertFalse(v1.withValue("risk_level", "WARNING").canControl(Action.ISOLATE, time))
        assertFalse(v1.withValue("risk_level", "WARNING").canControl(Action.POWER, time))
    }

    @Test
    fun otaVersionComparisonRejectsDowngradeAndUnrecognizedVersions() {
        assertTrue(newerVersion("2.2.5", "2.2.10"))
        assertFalse(newerVersion("2.2.5", "2.2.5"))
        assertFalse(newerVersion("2.2.5", "2.2.4"))
        assertFalse(newerVersion("2.2.5", "2.2.6-beta"))
        assertFalse(newerVersion(null, "2.2.6"))
    }

    private fun Device.withValue(key: String, value: String) =
        copy(telemetry = telemetry + (key to Reading(time, value)))

    private fun device() = Device(
        "test", V1_NAME, V1_PROFILE, "profile",
        mapOf("capabilities" to "mlx90614,signed_ota,ble_wifi", "actuator_rpc_version" to "1",
            Action.POWER.flag to "true", Action.ISOLATE.flag to "true", Action.OPEN.flag to "true")
            .mapValues { Reading(time, it.value) },
        mapOf("active" to Reading(time, "true")),
        mapOf(
            "schema_version" to "1", "risk_level" to "NORMAL", "monitoring_status" to "OK",
            "persistence_health" to "1", "actuator_command_fault" to "false", "time_synced" to "true",
            "emergency_latched" to "false", "valve_close_demand" to "false",
            "relay_applied" to "ISOLATE",
            "temp_object_c" to "28.77", "gy906_quality" to "VALID"
        ).mapValues { Reading(time, it.value) }
    )
}
