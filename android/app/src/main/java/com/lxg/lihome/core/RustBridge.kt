package com.lxg.lihome.core

import org.json.JSONArray
import org.json.JSONObject

data class ZDevice(
    val mac: String,
    val kind: String,
    val name: String,
    val ip: String?,
    val firmware: String?,
    val online: Boolean,
    val summary: String,
    val telemetry: JSONObject,
)

data class HistoryPoint(val t: Long, val v: Double, val source: String?)

data class FrameEvent(
    val mac: String,
    val kind: String,
    val type: String,
    val payload: JSONObject?,
)

data class ProvisionGuide(val step: String, val title: String, val detail: String)

object RustBridge {
    init {
        System.loadLibrary("zcontrol_core")
    }

    @JvmStatic private external fun nativeInit(dbPath: String): String
    @JvmStatic private external fun nativeDiscover(): String
    @JvmStatic private external fun nativeDevices(): String
    @JvmStatic private external fun nativeCommand(mac: String, commandJson: String): String
    @JvmStatic private external fun nativeHistory(mac: String, field: String, range: String): String
    @JvmStatic private external fun nativeSetMqtt(uri: String, port: Int, user: String, password: String): String
    @JvmStatic private external fun nativeActivate(mac: String, code: String): String
    @JvmStatic private external fun nativeOta(mac: String, url: String): String
    @JvmStatic private external fun nativeVersion(mac: String): String
    @JvmStatic private external fun nativeLock(mac: String): String
    @JvmStatic private external fun nativeProvisionGuide(kind: String): String
    @JvmStatic private external fun nativePoll(): String
    @JvmStatic private external fun nativePruneHistory(beforeSecs: Long): String

    fun init(dbPath: String): JSONObject = call { nativeInit(dbPath) } as JSONObject

    fun discover(): List<ZDevice> {
        val array = call { nativeDiscover() } as JSONArray
        return (0 until array.length()).map { array.getJSONObject(it) }.map { it.toDevice() }
    }

    fun devices(): List<ZDevice> {
        val array = call { nativeDevices() } as JSONArray
        return (0 until array.length()).map { array.getJSONObject(it) }.map { it.toDevice() }
    }

    fun command(mac: String, command: JSONObject): JSONObject =
        call { nativeCommand(mac, command.toString()) } as JSONObject

    fun history(mac: String, field: String, range: String): List<HistoryPoint> {
        val array = call { nativeHistory(mac, field, range) } as JSONArray
        return (0 until array.length()).map { array.getJSONObject(it) }.map { row ->
            HistoryPoint(row.getLong("t"), row.getDouble("v"), row.optString("source").ifBlank { null })
        }
    }

    fun setMqtt(uri: String, port: Int, user: String, password: String): JSONObject =
        call { nativeSetMqtt(uri, port, user, password) } as JSONObject

    fun activate(mac: String, code: String): JSONObject =
        call { nativeActivate(mac, code) } as JSONObject

    fun startOta(mac: String, url: String): JSONObject =
        call { nativeOta(mac, url) } as JSONObject

    fun queryVersion(mac: String): JSONObject =
        call { nativeVersion(mac) } as JSONObject

    fun queryLock(mac: String): JSONObject =
        call { nativeLock(mac) } as JSONObject

    /** Per-model provisioning guide. Pass the protocol code (e.g. `zM1`); blank falls back to zTC1. */
    fun provisionGuide(kind: String): List<ProvisionGuide> {
        val array = call { nativeProvisionGuide(kind) } as JSONArray
        return (0 until array.length()).map { array.getJSONObject(it) }.map { row ->
            ProvisionGuide(row.optString("step"), row.optString("title"), row.optString("detail"))
        }
    }

    /** Delete history samples older than [beforeSecs] (Unix seconds). Returns deleted row count. */
    fun pruneHistory(beforeSecs: Long): Int {
        val data = call { nativePruneHistory(beforeSecs) } as JSONObject
        return data.optInt("deleted", 0)
    }

    fun poll(): FrameEvent? {
        val data = call { nativePoll() } ?: return null
        val obj = data as JSONObject
        return FrameEvent(
            mac = obj.optString("mac"),
            kind = obj.optString("kind"),
            type = obj.optString("type"),
            payload = obj.optJSONObject("payload"),
        )
    }

    private fun call(block: () -> String): Any? {
        val root = JSONObject(block())
        if (!root.optBoolean("ok")) {
            throw IllegalStateException(root.optString("error", "native call failed"))
        }
        val data = root.opt("data")
        return if (data === JSONObject.NULL) null else data
    }

    private fun JSONObject.toDevice(): ZDevice = ZDevice(
        mac = optString("mac"),
        kind = optString("kind"),
        name = optString("name"),
        ip = optString("ip").ifBlank { null },
        firmware = optString("firmware").ifBlank { null },
        online = optBoolean("online"),
        summary = optString("summary"),
        telemetry = optJSONObject("telemetry") ?: JSONObject(),
    )
}
