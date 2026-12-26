package com.lxg.lihome.core

import android.content.ContentResolver
import android.net.Uri
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/**
 * Serves a locally picked `.bin` firmware over the phone's LAN address so
 * zControl devices can download it via `setting.ota` without an external
 * firmware server (the official Phicomm OTA endpoint is no longer available).
 *
 * The zM1 v0.1.4 OTA client (verified in the firmware binary) sends
 * `GET /firmware.bin HTTP/1.1` with `Host: <ip>:<port>`, `Connection: close`
 * and `Range: bytes=<start>-<end>` for every chunk, opening a new TCP
 * connection each time. Re-opening the SAF stream and seeking to `start` on
 * every request would read O(n^2) bytes for a 600 KB image, so the whole file
 * is read into memory once here and every response is written straight from
 * the cached byte array.
 *
 * The server binds an ephemeral high port on 0.0.0.0 and exposes only
 * `GET /firmware.bin`. Failures answer `500` so the device can abort instead
 * of waiting for a socket timeout. Stop it when the app leaves the foreground
 * or a firmware is replaced.
 */
class LocalFirmwareServer(
    resolver: ContentResolver,
    uri: Uri,
    val fileName: String,
    declaredSize: Long,
) {
    @Volatile
    private var running = true
    private var serverSocket: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "firmware-http").apply { isDaemon = true }
    }

    /** Complete firmware image, cached once so Range requests never re-read the URI. */
    private val payload: ByteArray

    /** Actual byte length of the cached image (source of truth for Content-Length). */
    val sizeBytes: Long

    val url: String

    init {
        require(declaredSize > 0) { "固件文件为空，请重新选择 .bin 文件" }
        require(declaredSize <= MAX_CACHED_BYTES) {
            "固件文件过大（${declaredSize / 1024 / 1024} MB），OTA 仅支持 8 MB 以内"
        }
        payload = readPayload(resolver, uri, declaredSize)
        sizeBytes = payload.size.toLong()
        val lanIp = findLanIp()
            ?: throw IllegalStateException("未检测到局域网 IP，请先连接 Wi-Fi")
        val socket = ServerSocket(0, 8, InetAddress.getByName("0.0.0.0"))
        serverSocket = socket
        url = "http://$lanIp:${socket.localPort}/firmware.bin"
        pool.execute { acceptLoop(socket) }
        Log.i(TAG, "serving $fileName ($sizeBytes bytes) at $url")
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        pool.shutdownNow()
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running) {
            val client = try {
                socket.accept()
            } catch (_: IOException) {
                break
            }
            pool.execute { handle(client) }
        }
    }

    private fun handle(client: Socket) {
        client.use { sock ->
            var responded = false
            try {
                sock.soTimeout = 5000
                val input = sock.getInputStream()
                val requestLine = readLine(input) ?: return
                var rangeHeader: String? = null
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("range:", ignoreCase = true)) {
                        rangeHeader = line.substringAfter(":").trim()
                    }
                }
                val parts = requestLine.split(" ")
                val path = parts.getOrNull(1) ?: ""
                if (parts.getOrNull(0) != "GET" || path != "/firmware.bin") {
                    sendHeader(sock, 404, "Not Found", 0, null)
                    responded = true
                    return
                }
                val start: Long
                val end: Long
                val partial = rangeHeader != null
                if (rangeHeader != null) {
                    val match = Regex("""bytes=(\d*)-(\d*)""").find(rangeHeader)
                    if (match == null) {
                        sendHeader(sock, 416, "Range Not Satisfiable", 0, "bytes */$sizeBytes")
                        responded = true
                        return
                    }
                    val from = match.groupValues[1].toLongOrNull()
                    val to = match.groupValues[2].toLongOrNull()
                    when {
                        from == null && to != null -> {
                            start = (sizeBytes - to).coerceAtLeast(0)
                            end = sizeBytes - 1
                        }
                        from != null -> {
                            start = from.coerceAtMost(sizeBytes)
                            end = (to ?: (sizeBytes - 1)).coerceAtMost(sizeBytes - 1)
                        }
                        else -> {
                            sendHeader(sock, 416, "Range Not Satisfiable", 0, "bytes */$sizeBytes")
                            responded = true
                            return
                        }
                    }
                    if (start > end || start >= sizeBytes) {
                        sendHeader(sock, 416, "Range Not Satisfiable", 0, "bytes */$sizeBytes")
                        responded = true
                        return
                    }
                } else {
                    start = 0
                    end = sizeBytes - 1
                }
                val length = end - start + 1
                sendHeader(
                    sock,
                    if (partial) 206 else 200,
                    if (partial) "Partial Content" else "OK",
                    length,
                    if (partial) "bytes $start-$end/$sizeBytes" else null,
                )
                responded = true
                sock.soTimeout = 30000
                val out = sock.getOutputStream()
                out.write(payload, start.toInt(), length.toInt())
                out.flush()
            } catch (e: Exception) {
                Log.w(TAG, "serve $fileName failed", e)
                if (!responded) {
                    runCatching { sendHeader(sock, 500, "Internal Server Error", 0, null) }
                }
            }
        }
    }

    private fun readPayload(resolver: ContentResolver, uri: Uri, initialCapacity: Long): ByteArray {
        val stream = resolver.openInputStream(uri)
            ?: throw IllegalStateException("无法读取固件文件，请重新选择 .bin 文件")
        stream.use { input ->
            val out = ByteArrayOutputStream(initialCapacity.coerceAtMost(MAX_CACHED_BYTES).toInt())
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                total += read
                if (total > MAX_CACHED_BYTES) {
                    throw IllegalStateException("固件文件超过 8 MB，无法用于 OTA")
                }
                out.write(buf, 0, read)
            }
            return out.toByteArray()
        }
    }

    private fun sendHeader(
        sock: Socket,
        code: Int,
        reason: String,
        length: Long,
        contentRange: String?,
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 $code $reason\r\n")
        sb.append("Content-Type: application/octet-stream\r\n")
        sb.append("Content-Length: $length\r\n")
        sb.append("Accept-Ranges: bytes\r\n")
        sb.append("Cache-Control: no-store\r\n")
        sb.append("Connection: close\r\n")
        if (contentRange != null) sb.append("Content-Range: $contentRange\r\n")
        sb.append("\r\n")
        val out = sock.getOutputStream()
        out.write(sb.toString().toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val buf = ByteArray(256)
        var len = 0
        while (true) {
            val b = input.read()
            if (b < 0) return if (len == 0) null else String(buf, 0, len, Charsets.US_ASCII)
            if (b == '\n'.code) {
                if (len > 0 && buf[len - 1] == '\r'.code.toByte()) len--
                return String(buf, 0, len, Charsets.US_ASCII)
            }
            if (len < buf.size) buf[len++] = b.toByte()
        }
    }

    companion object {
        private const val TAG = "FirmwareServer"

        /** OTA images are ~600 KB; anything larger is rejected before buffering. */
        private const val MAX_CACHED_BYTES = 8L * 1024 * 1024

        /** Prefer the Wi-Fi IPv4 address, which shares the subnet with the devices. */
        fun findLanIp(): String? {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            val candidates = mutableListOf<Pair<Int, String>>()
            for (ni in interfaces) {
                if (!ni.isUp || ni.isLoopback || ni.isVirtual) continue
                val name = ni.name.lowercase()
                val priority = when {
                    name.startsWith("wlan") || name.startsWith("wlp") -> 0
                    name.startsWith("eth") || name.startsWith("enp") -> 1
                    else -> 2
                }
                for (addr in ni.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        candidates.add(priority to ip)
                    }
                }
            }
            return candidates.sortedBy { it.first }.firstOrNull()?.second
        }
    }
}
