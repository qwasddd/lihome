package com.lxg.lihome

import android.app.UiAutomation
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lxg.lihome.core.LocalFirmwareServer
import com.lxg.lihome.core.RustBridge
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.atomic.AtomicReference
import java.security.MessageDigest
import java.util.Locale

/**
 * On-device verification for the zM1 changes:
 *  1. the new "传感器上报" (interval) card is reachable and rendered in the detail page;
 *  2. LocalFirmwareServer serves the real zM1 v0.1.4 image over the phone's Wi-Fi address
 *     with device-style `Range` chunks (no OTA command is ever sent);
 *  3. the `interval` JNI command round-trips on the real device, rejects out-of-range
 *     values natively, and leaves the device restored to the default 5s.
 *
 * MIUI restrictions workaround:
 *  - launching an activity from the instrumented process itself is blocked
 *    ("Abort background activity starts"), so the harness starts `am instrument`
 *    first and then runs `adb shell am start -n com.lxg.lihome/.MainActivity`;
 *  - input injection (UiAutomator gestures / `input tap`) is blocked with
 *    INJECT_EVENTS, so the UI is driven purely through accessibility node
 *    actions (ACTION_CLICK / ACTION_SCROLL_FORWARD), which execute inside the
 *    app process and are not subject to input injection checks.
 *
 * Example:
 *   adb shell "am instrument -w \
 *     -e class com.lxg.lihome.DeviceVerifyTest#zm1DetailShowsSensorIntervalCard \
 *     com.lxg.lihome/androidx.test.runner.AndroidJUnitRunner > /data/local/tmp/inst.log 2>&1 & \
 *     sleep 6; am start -n com.lxg.lihome/.MainActivity; wait; cat /data/local/tmp/inst.log"
 */
@RunWith(AndroidJUnit4::class)
class DeviceVerifyTest {
    private val tag = "LihomeVerify"
    private val zm1Mac = "b0f8931daaf3"
    private val zm1Name = "斐讯空气检测仪"
    private val firmwareName = "zM1-v0.1.4.ota.bin"

    /** Dismisses MIUI's "USB debugging (Security settings)" warning dialog if it is covering the app. */
    @Test
    fun dismissMiuiAdbInputDialog() {
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        repeat(4) {
            val r = root(ui) ?: return@repeat
            val pkg = r.packageName?.toString()
            Log.i(tag, "ACTIVE_PKG=$pkg texts=${collectTexts(ui) { true }.take(8)}")
            if (pkg != "com.miui.securitycenter") return
            val clicked = clickMatching(ui, attempts = 3) { n -> n.text?.toString() == "取消" }
            Log.i(tag, "DISMISS_DIALOG=$clicked")
            SystemClock.sleep(1000)
        }
    }

    /** The top-bar info icon was replaced by a real "scan devices" action. */
    @Test
    fun topBarRefreshScanWorks() {
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        ensureActivity(ui)
        SystemClock.sleep(1200)
        val screenHeight = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.heightPixels
        val clicked = clickMatching(ui, attempts = 5) { n ->
            nodeText(n) == "刷新数据" && boundsOf(n).centerY() < screenHeight * 0.15f
        }
        Log.i(tag, "TOP_BAR_REFRESH_CLICKED=$clicked")
        assertTrue("顶栏未找到刷新按钮", clicked)
        val finished = waitText(ui, "已刷新", contains = true, timeoutMs = 15000) ||
            waitText(ui, "刷新失败", contains = true, timeoutMs = 3000)
        Log.i(tag, "TOP_BAR_REFRESH_DONE=$finished texts=${settledTexts(ui).take(8)}")
        assertTrue("顶栏刷新未给出结果反馈", finished)
    }

    /** Formaldehyde (hcho) is included in the history trend metric chips and has real samples. */
    @Test
    fun hchoHistoryTrendHasData() {
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        ensureActivity(ui)
        val rows = RustBridge.history(zm1Mac, "hcho", "24h")
        Log.i(tag, "HCHO_HISTORY_ROWS=${rows.size} last=${rows.lastOrNull()?.v}")
        assertTrue("甲醛历史无数据", rows.isNotEmpty())
        val scrolled = scrollToText(ui, "历史趋势", contains = true, maxSteps = 8)
        Log.i(tag, "HCHO_TREND_SCROLLED=$scrolled")
        val clicked = clickMatching(ui, attempts = 5) { n -> n.text?.toString() == "甲醛" }
        Log.i(tag, "HCHO_CHIP_CLICKED=$clicked")
        assertTrue("未找到甲醛趋势指标", clicked)
        SystemClock.sleep(1800)
        val texts = settledTexts(ui)
        Log.i(tag, "HCHO_TREND_TEXTS=${texts.take(24)}")
        assertTrue("趋势卡未显示 mg/m³", texts.any { it.contains("mg/m³") })
        val shot = runCatching { ui.takeScreenshot() }.getOrNull()
        if (shot != null) {
            val out = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null)
                ?: InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "verify_hcho_trend.png")
            FileOutputStream(out).use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
            Log.i(tag, "HCHO_SCREENSHOT=${out.absolutePath}")
        }
    }

    @Test
    fun zm1DetailShowsSensorIntervalCard() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ui = inst.uiAutomation
        val ctx = inst.targetContext
        ensureActivity(ui)
        SystemClock.sleep(1500)

        val screenHeight = ctx.resources.displayMetrics.heightPixels
        var onDevices = false
        var navAttempt = 0
        while (!onDevices && navAttempt < 5) {
            val navClicked = clickMatching(ui, attempts = 3) { n ->
                val label = n.text?.toString() ?: n.contentDescription?.toString() ?: ""
                label == "设备" && boundsOf(n).centerY() > screenHeight * 0.85f
            }
            onDevices = waitText(ui, "我的设备", timeoutMs = 2500) || waitText(ui, "扫描设备", timeoutMs = 1500)
            Log.i(tag, "UI_NAV attempt=$navAttempt clicked=$navClicked onDevices=$onDevices texts=${collectTexts(ui) { true }.take(10)}")
            navAttempt++
        }
        assertTrue("未进入设备页", onDevices)

        // Run the real scan button first so zM1 becomes online and its row stays in the
        // 在线设备 section (an offline->online move mid-click would dispose the clicked row).
        val scanClicked = clickMatching(ui, attempts = 3) { n -> n.text?.toString() == "扫描设备" }
        // nativeDiscover takes ~6.5s (5s window + 1.5s re-broadcast); give it margin so the
        // list settles before we look for the row.
        Log.i(tag, "UI_SCAN clicked=$scanClicked")
        SystemClock.sleep(9000)

        val rowFound = scrollToText(ui, zm1Name, contains = true, maxSteps = 10)
        Log.i(tag, "UI_ROW_FOUND=$rowFound texts=${settledTexts(ui).take(14)}")
        assertTrue("设备列表未找到 $zm1Name", rowFound)

        var entered = false
        var tries = 0
        while (!entered && tries < 6) {
            val clicked = clickMatching(ui, attempts = 2) { n -> nodeText(n).contains(zm1Name) }
            entered = waitText(ui, "设备身份", timeoutMs = 2500)
            Log.i(tag, "UI_ROW_CLICK try=$tries clicked=$clicked entered=$entered")
            tries++
        }
        assertTrue("未进入设备详情", entered)

        // The detail tab shares the tab-column scroll state with the devices list.
        // Normalize to the top, then sweep forward (and back if needed) one a11y
        // scroll step at a time until the interval card is fully on screen.
        var sweep = 0
        while (sweep < 12 && scrollBy(ui, forward = false)) sweep++
        SystemClock.sleep(600)

        var sawBrightness = false
        var sawIntervalSection = false
        var sawIntervalText = false
        var sawIntervalButton = false
        var intervalTexts: List<String> = emptyList()

        fun inspect(): Boolean {
            val all = settledTexts(ui)
            val texts = all.filter { it.contains("间隔") }
            if (all.any { it.contains("显示亮度") }) sawBrightness = true
            if (all.any { it == "传感器上报" }) sawIntervalSection = true
            if (texts.isNotEmpty()) {
                sawIntervalText = true
                intervalTexts = texts
            }
            if (all.any { it.contains("应用上报间隔") }) sawIntervalButton = true
            Log.i(tag, "UI_DETAIL bright=$sawBrightness section=$sawIntervalSection texts=$texts button=$sawIntervalButton")
            return texts.isNotEmpty() && sawIntervalButton && sawBrightness
        }

        var shotReady = false
        var forward = true
        var flips = 0
        while (sweep <= 16) {
            if (inspect()) {
                shotReady = true
                break
            }
            val moved = scrollBy(ui, forward = forward)
            if (!moved) {
                if (flips < 2) {
                    forward = !forward
                    flips++
                } else {
                    break
                }
            }
            sweep++
        }
        Log.i(tag, "UI_SAW bright=$sawBrightness section=$sawIntervalSection text=$sawIntervalText button=$sawIntervalButton shotReady=$shotReady sweeps=$sweep intervalTexts=$intervalTexts")

        assertTrue("未找到「显示亮度」滑块", sawBrightness)
        assertTrue("未找到「传感器上报」区块", sawIntervalSection)
        assertTrue("未找到「上报间隔」显示文本", sawIntervalText && intervalTexts.isNotEmpty())
        assertTrue("未找到「应用上报间隔」按钮", sawIntervalButton)
        assertTrue("传感器上报卡片未完整显示", shotReady)

        Log.i(tag, "UI_SHOT_READY")
        SystemClock.sleep(3500)
        val shot = runCatching { ui.takeScreenshot() }.getOrNull()
        if (shot != null) {
            val out = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "verify_zm1_interval_card.png")
            FileOutputStream(out).use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
            Log.i(tag, "UI_SCREENSHOT=${out.absolutePath} bytes=${out.length()}")
        } else {
            Log.w(tag, "UI_SCREENSHOT=null")
        }
        Log.i(tag, "UI_SELF_CHECK=PASS")
    }

    @Test
    fun localFirmwareServerServesDeviceStyleRanges() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val file = File(ctx.getExternalFilesDir(null), firmwareName)
        assertTrue("固件文件不存在: ${file.absolutePath}", file.isFile && file.length() > 0)
        val size = file.length().toInt()
        val expectedSha = sha256(file.readBytes())

        val server = LocalFirmwareServer(ctx.contentResolver, Uri.fromFile(file), file.name, file.length())
        try {
            assertEquals("sizeBytes 应等于实际文件长度", file.length(), server.sizeBytes)
            Log.i(tag, "FIRMWARE_URL=${server.url}")
            Log.i(tag, "FIRMWARE_SIZE=${server.sizeBytes}")

            // 1) Full GET behaves like a plain download.
            val full = httpGet(server.url, null)
            assertEquals("full GET status", 200, full.code)
            assertEquals("full GET Content-Length", size.toString(), full.contentLength)
            assertEquals("full GET sha256", expectedSha, sha256(full.body))

            // 2) Device-style chunked Range requests (new TCP connection per chunk, Connection: close).
            val chunk = 64 * 1024
            var offset = 0
            var chunks = 0
            while (offset < size) {
                val end = minOf(offset + chunk - 1, size - 1)
                val part = httpGet(server.url, "bytes=$offset-$end")
                assertEquals("chunk $chunks status", 206, part.code)
                assertEquals("chunk $chunks Content-Range", "bytes $offset-$end/$size", part.contentRange)
                assertEquals("chunk $chunks Content-Length", (end - offset + 1).toString(), part.contentLength)
                assertSliceMatches(file, offset, part.body)
                offset = end + 1
                chunks++
            }
            Log.i(tag, "FIRMWARE_CHUNKS_OK=$chunks")

            // 3) Wrong path -> 404, unsatisfiable range -> 416, suffix range -> last bytes.
            assertEquals(404, httpGet(server.url.replace("/firmware.bin", "/other.bin"), null).code)
            assertEquals(416, httpGet(server.url, "bytes=${size + 10}-").code)
            val suffix = httpGet(server.url, "bytes=-16")
            assertEquals(206, suffix.code)
            assertSliceMatches(file, size - 16, suffix.body)

            Log.i(tag, "FIRMWARE_SELF_CHECK=PASS")
            // Keep serving briefly so the PC can hit the same LAN URL concurrently.
            SystemClock.sleep(20000)
        } finally {
            server.stop()
        }
    }

    @Test
    fun zm1IntervalCommandRoundTripOnDevice() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        // No UI needed: initialize the native core directly so this test also runs while the
        // phone screen is locked (MIUI blocks waking the display from adb).
        RustBridge.init(File(ctx.filesDir, "zcontrol.db").absolutePath)
        SystemClock.sleep(1000)

        // Note: the device's UDP telemetry is request/event driven (a 45s idle observation
        // produced zero frames), and no MQTT broker is configured, so the sensor reporting
        // cadence that `interval` governs is not observable from this app. What IS verifiable
        // on the real device is the whole JNI -> command encoder path and its validation.
        val echo30 = RustBridge.command(zm1Mac, JSONObject().put("type", "interval").put("seconds", 30))
        Log.i(tag, "INTERVAL_SET30_ECHO=$echo30")
        assertEquals("编码结果应回显 interval=30", 30, echo30.optInt("interval"))
        assertEquals("编码结果应带 mac", zm1Mac, echo30.optString("mac"))

        val zeroErr = runCatching {
            RustBridge.command(zm1Mac, JSONObject().put("type", "interval").put("seconds", 0))
        }.exceptionOrNull()?.message
        Log.i(tag, "INTERVAL_ZERO_ERROR=$zeroErr")
        assertTrue("seconds=0 应被原生编码器拒绝，实际: $zeroErr", zeroErr != null && zeroErr.contains("interval", ignoreCase = true))

        val bigErr = runCatching {
            RustBridge.command(zm1Mac, JSONObject().put("type", "interval").put("seconds", 3601))
        }.exceptionOrNull()?.message
        Log.i(tag, "INTERVAL_3601_ERROR=$bigErr")
        assertTrue("seconds=3601 应被原生编码器拒绝，实际: $bigErr", bigErr != null && bigErr.contains("interval", ignoreCase = true))

        // Restore the documented default (5s) so nothing is left changed on the device.
        val echo5 = RustBridge.command(zm1Mac, JSONObject().put("type", "interval").put("seconds", 5))
        Log.i(tag, "INTERVAL_RESTORE5_ECHO=$echo5")
        assertEquals("恢复默认 interval=5", 5, echo5.optInt("interval"))

        val devices = RustBridge.devices()
        Log.i(tag, "INTERVAL_AFTER_DEVICES=${devices.map { "${it.name}:${it.online}" }}")
        assertTrue("恢复默认后仍应能读取设备列表", devices.isNotEmpty())
        Log.i(tag, "INTERVAL_SELF_CHECK=PASS")
    }

    /**
     * Emulates the real zM1 v0.1.4 UDP discovery + sensor frames and verifies:
     *  - the device is displayed as "斐讯空气检测仪" instead of `zM1_AAF3`;
     *  - firmware `PM25` / `formaldehyde` string fields are normalized into numeric
     *    `pm25` / `hcho` telemetry and recorded into SQLite history.
     * Uses a separate SQLite file so the user's real device database is untouched.
     */
    @Test
    fun zm1SensorFieldsAndDisplayNameEndToEnd() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val testDb = File(ctx.filesDir, "zcontrol_zm1_verify.db")
        listOf("", "-journal", "-wal", "-shm").forEach { File(testDb.absolutePath + it).delete() }
        val init = RustBridge.init(testDb.absolutePath)
        assertEquals("nativeInit failed: $init", "ready", init.optString("mode"))

        val sock = DatagramSocket(10182)
        sock.broadcast = true
        sock.soTimeout = 500
        val loopback = InetAddress.getByName("127.0.0.1")
        val sensor = """{"mac":"$zm1Mac","temperature":"23.5","humidity":"46.0","formaldehyde":"0.03","PM25":"12"}"""
        val worker = Thread {
            val deadline = System.currentTimeMillis() + 20000
            val buf = ByteArray(1024)
            while (System.currentTimeMillis() < deadline && !Thread.currentThread().isInterrupted) {
                try {
                    val pkt = DatagramPacket(buf, buf.size)
                    sock.receive(pkt)
                    val req = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                    Log.i(tag, "ZM1_UDP_RECV=$req")
                    if (req.contains("device report")) {
                        val reply = """{"name":"zM1_AAF3","type":4,"type_name":"zM1","mac":"$zm1Mac","ip":"192.168.1.117"}""".toByteArray(Charsets.UTF_8)
                        sock.send(DatagramPacket(reply, reply.size, loopback, 10181))
                        val frame = sensor.toByteArray(Charsets.UTF_8)
                        sock.send(DatagramPacket(frame, frame.size, loopback, 10181))
                    }
                } catch (_: SocketTimeoutException) {
                    // keep polling
                } catch (e: Exception) {
                    Log.w(tag, "ZM1_UDP_ERR=${e.message}")
                }
            }
        }
        worker.start()
        try {
            RustBridge.discover()
            val zm1 = RustBridge.devices().firstOrNull { it.mac == zm1Mac }
            assertNotNull("未通过 UDP 发现 zM1 设备", zm1)
            assertEquals("zM1", zm1!!.kind)
            assertEquals("设备名应为斐讯空气检测仪", zm1Name, zm1.name)

            var eventMac = ""
            for (i in 0..8) {
                val ev = RustBridge.poll() ?: break
                eventMac = ev.mac
                if (ev.mac == zm1Mac && ev.payload?.has("PM25") == true) break
            }
            Log.i(tag, "ZM1_UDP_EVENT=$eventMac")
            val updated = RustBridge.devices().first { it.mac == zm1Mac }
            assertEquals(zm1Name, updated.name)
            assertEquals(12.0, updated.telemetry.getDouble("pm25"), 0.01)
            assertEquals(0.03, updated.telemetry.getDouble("hcho"), 0.001)
            assertEquals("23.5", updated.telemetry.getString("temperature"))
            assertFalse("原始固件别名应已归一化", updated.telemetry.has("PM25") || updated.telemetry.has("formaldehyde"))
            assertTrue("PM2.5 应写入历史", RustBridge.history(zm1Mac, "pm25", "24h").isNotEmpty())
            assertTrue("甲醛应写入历史", RustBridge.history(zm1Mac, "hcho", "24h").isNotEmpty())
            Log.i(tag, "ZM1_SENSOR_SELF_CHECK=PASS")
        } finally {
            worker.interrupt()
            sock.close()
            RustBridge.init(File(ctx.filesDir, "zcontrol.db").absolutePath)
        }
    }

    // ---- accessibility helpers (no input injection) ----

    private fun root(ui: UiAutomation): AccessibilityNodeInfo? = ui.rootInActiveWindow

    private fun allNodes(root: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> {
        if (root == null) return emptyList()
        val out = ArrayList<AccessibilityNodeInfo>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            out.add(n)
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { queue.add(it) }
            }
        }
        return out
    }

    private fun nodeText(n: AccessibilityNodeInfo): String {
        val t = n.text?.toString() ?: ""
        val cd = n.contentDescription?.toString() ?: ""
        return if (t.isEmpty()) cd else t
    }

    private fun hasText(ui: UiAutomation, text: String, contains: Boolean = false): Boolean =
        allNodes(root(ui)).any { n ->
            val t = nodeText(n)
            if (contains) t.contains(text) else t == text
        }

    private fun collectTexts(ui: UiAutomation, test: (String) -> Boolean): List<String> =
        allNodes(root(ui)).map { nodeText(it) }.filter { it.isNotEmpty() && test(it) }.distinct()

    private fun waitText(ui: UiAutomation, text: String, contains: Boolean = false, timeoutMs: Long = 20000): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (hasText(ui, text, contains)) return true
            SystemClock.sleep(400)
        }
        return false
    }

    private fun clickableAncestor(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var cur = n
        var depth = 0
        while (cur != null && depth < 12) {
            if (cur.isClickable) return cur
            cur = cur.parent
            depth++
        }
        return null
    }

    private fun clickMatching(ui: UiAutomation, attempts: Int = 15, pred: (AccessibilityNodeInfo) -> Boolean): Boolean {
        repeat(attempts) {
            for (n in allNodes(root(ui))) {
                if (!pred(n)) continue
                val target = clickableAncestor(n) ?: continue
                if (target.isEnabled && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            }
            SystemClock.sleep(400)
        }
        return false
    }

    private fun boundsOf(n: AccessibilityNodeInfo): Rect {
        val r = Rect()
        n.getBoundsInScreen(r)
        return r
    }

    /** Reads the visible texts and waits until two consecutive snapshots agree (scroll/anim settle). */
    private fun settledTexts(ui: UiAutomation): List<String> {
        var prev = collectTexts(ui) { true }
        repeat(6) {
            SystemClock.sleep(220)
            val cur = collectTexts(ui) { true }
            if (cur == prev) return cur
            prev = cur
        }
        return prev
    }

    private fun scrollBy(ui: UiAutomation, forward: Boolean): Boolean {
        val scrollable = allNodes(root(ui))
            .filter { it.isScrollable }
            .maxByOrNull { val b = boundsOf(it); b.width().toLong() * b.height() }
            ?: return false
        val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        val ok = scrollable.performAction(action)
        SystemClock.sleep(500)
        return ok
    }

    /** Scrolls until [text] shows up in a settled snapshot, trying forward then back. */
    private fun scrollToText(ui: UiAutomation, text: String, contains: Boolean = false, maxSteps: Int = 10): Boolean {
        fun hit(): Boolean = settledTexts(ui).any { if (contains) it.contains(text) else it == text }
        if (hit()) return true
        var forward = true
        var flips = 0
        var steps = 0
        while (steps < maxSteps) {
            val moved = scrollBy(ui, forward = forward)
            if (hit()) return true
            if (!moved) {
                if (flips < 2) {
                    forward = !forward
                    flips++
                } else {
                    break
                }
            }
            steps++
        }
        return false
    }

    /** Waits for the externally launched MainActivity (adb shell am start) to show its first frame. */
    private fun ensureActivity(ui: UiAutomation) {
        assertTrue("应用界面未出现（概览页）", waitText(ui, "概览", timeoutMs = 60000))
    }

    // ---- HTTP helpers ----

    private data class Resp(val code: Int, val contentLength: String?, val contentRange: String?, val body: ByteArray)

    private fun httpGet(url: String, range: String?): Resp {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 5000
            conn.readTimeout = 20000
            conn.requestMethod = "GET"
            conn.setRequestProperty("Connection", "close")
            if (range != null) conn.setRequestProperty("Range", range)
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
            return Resp(code, conn.getHeaderField("Content-Length"), conn.getHeaderField("Content-Range"), body)
        } finally {
            conn.disconnect()
        }
    }

    private fun assertSliceMatches(file: File, start: Int, body: ByteArray) {
        val buf = ByteArray(body.size)
        RandomAccessFile(file, "r").use {
            it.seek(start.toLong())
            it.readFully(buf)
        }
        assertArrayEquals("slice mismatch at $start", buf, body)
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { String.format(Locale.US, "%02x", it) }

    // ---- S3 ESPHome / zControl UDP end-to-end ----

    /**
     * Emulates the S3 ESPHome UDP firmware on port 10182 and verifies the full
     * lihome App chain: discovery -> plug_0 command -> telemetry ingest.
     * Uses a separate SQLite file so the user's real device database is untouched.
     */
    @Test
    fun s3UdpDiscoveryAndControlRoundTrip() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val testDb = File(ctx.filesDir, "zcontrol_s3_verify.db")
        listOf("", "-journal", "-wal", "-shm").forEach { File(testDb.absolutePath + it).delete() }
        val init = RustBridge.init(testDb.absolutePath)
        assertEquals("nativeInit failed: $init", "ready", init.optString("mode"))

        val s3Mac = "a4cf12ab34cd"
        val sock = DatagramSocket(10182)
        sock.broadcast = true
        sock.soTimeout = 500
        val lastCommand = AtomicReference<String?>(null)
        val loopback = InetAddress.getByName("127.0.0.1")
        val worker = Thread {
            val deadline = System.currentTimeMillis() + 25000
            val buf = ByteArray(1024)
            while (System.currentTimeMillis() < deadline && !Thread.currentThread().isInterrupted) {
                try {
                    val pkt = DatagramPacket(buf, buf.size)
                    sock.receive(pkt)
                    val req = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                    Log.i(tag, "S3_UDP_RECV=$req")
                    if (req.contains("device report")) {
                        val reply = """{"type_name":"S3","mac":"$s3Mac","name":"S3 排插","ip":"192.168.1.88"}""".toByteArray(Charsets.UTF_8)
                        sock.send(DatagramPacket(reply, reply.size, loopback, 10181))
                    } else if (req.contains("plug_0")) {
                        lastCommand.set(req)
                    }
                } catch (_: SocketTimeoutException) {
                    // keep polling
                } catch (e: Exception) {
                    Log.w(tag, "S3_UDP_ERR=${e.message}")
                }
            }
        }
        worker.start()
        try {
            RustBridge.discover()
            val s3 = RustBridge.devices().firstOrNull { it.mac == s3Mac }
            assertNotNull("未通过 UDP 发现 S3 设备", s3)
            assertEquals("S3", s3!!.kind)
            assertEquals("S3 智能排插", s3.name)

            val res = RustBridge.command(
                s3Mac,
                JSONObject().put("type", "plug").put("index", 0).put("on", true),
            )
            assertEquals("下发 plug 命令编码错误: $res", 1, res.getJSONObject("plug_0").getInt("on"))
            for (i in 0..20) {
                if (lastCommand.get() != null) break
                SystemClock.sleep(200)
            }
            val frame = JSONObject(lastCommand.get() ?: "{}")
            assertEquals("S3_UDP_CMD", "{\"mac\":\"$s3Mac\",\"plug_0\":{\"on\":1}}", frame.toString())

            // UDP state frames must NOT carry type_name (that would be parsed as a discovery reply);
            // infer_kind uses the "S3_" name prefix instead.
            val state = """{"mac":"$s3Mac","name":"S3_a4cd","plug_0":{"on":1},"power":35.5,"voltage":220.1,"current":0.16,"energy":12.3,"alarm_ln_reverse":0,"alarm_no_ground":1}""".toByteArray(Charsets.UTF_8)
            sock.send(DatagramPacket(state, state.size, loopback, 10181))
            // Without the Activity's poll loop, the test must drain the inbound queue itself.
            var eventMac = ""
            for (i in 0..5) {
                val ev = RustBridge.poll() ?: break
                eventMac = ev.mac
                if (ev.mac == s3Mac && ev.payload?.has("power") == true) break
            }
            Log.i(tag, "S3_UDP_EVENT=$eventMac")
            val updated = RustBridge.devices().first { it.mac == s3Mac }
            assertEquals(35.5, updated.telemetry.getDouble("power"), 0.01)
            assertEquals(220.1, updated.telemetry.getDouble("voltage"), 0.01)
            assertEquals(1, updated.telemetry.getInt("alarm_no_ground"))
            Log.i(tag, "S3_UDP_E2E=PASS")
        } finally {
            worker.interrupt()
            sock.close()
            RustBridge.init(File(ctx.filesDir, "zcontrol.db").absolutePath)
        }
    }
}
