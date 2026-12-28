package com.tvguard.box.setup

import com.tvguard.box.data.GuardPrefs
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight local-LAN HTTP server running ONLY while MainActivity is open,
 * allowing parents to scan a QR code from their phone and paste the Telegram Bot Token
 * instead of typing it with a TV remote.
 */
class LocalSetupServer(
    private val prefs: GuardPrefs,
    private val onConfigSavedFromPhone: (summary: String) -> Unit
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null

    val sessionKey: String = generateKey()
    var boundPort: Int = 8765
        private set

    fun start(): String? {
        if (running.get()) return buildUrl()
        val ip = getLocalIpv4Address() ?: return null

        var opened: ServerSocket? = null
        for (port in 8765..8775) {
            try {
                opened = ServerSocket(port)
                boundPort = port
                break
            } catch (_: Exception) {
            }
        }
        val socket = opened ?: return null
        serverSocket = socket
        running.set(true)

        acceptThread = Thread {
            while (running.get()) {
                try {
                    val client = socket.accept()
                    Thread { handleClient(client) }.start()
                } catch (_: Exception) {
                    if (!running.get()) break
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

        return "http://$ip:$boundPort/?k=$sessionKey"
    }

    fun stop() {
        running.set(false)
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        acceptThread = null
    }

    private fun buildUrl(): String? {
        val ip = getLocalIpv4Address() ?: return null
        return "http://$ip:$boundPort/?k=$sessionKey"
    }

    private fun handleClient(client: Socket) {
        client.use { sock ->
            try {
                sock.soTimeout = 5000
                val input = BufferedInputStream(sock.getInputStream())
                val rawHeader = readUntilHeaderEnd(input) ?: return
                val lines = rawHeader.split("\r\n")
                if (lines.isEmpty()) return

                val reqParts = lines[0].split(" ")
                if (reqParts.size < 2) return
                val method = reqParts[0].uppercase()
                val fullPath = reqParts[1]
                val path = fullPath.substringBefore("?")
                val query = fullPath.substringAfter("?", "")
                val queryParams = parseFormEncoded(query)

                if (queryParams["k"] != sessionKey) {
                    sendResponse(
                        sock,
                        403,
                        "text/html; charset=utf-8",
                        "<html><body style='font-family:sans-serif;background:#0f172a;color:#f8fafc;padding:24px;'>" +
                            "<h3>⛔ Phiên không hợp lệ</h3><p>Vui lòng quét lại mã QR mới nhất trên màn hình TV.</p></body></html>"
                    )
                    return
                }

                var contentLength = 0
                for (i in 1 until lines.size) {
                    val colon = lines[i].indexOf(':')
                    if (colon > 0) {
                        val name = lines[i].substring(0, colon).trim()
                        if (name.equals("Content-Length", ignoreCase = true)) {
                            contentLength = lines[i].substring(colon + 1).trim().toIntOrNull() ?: 0
                        }
                    }
                }

                if (method == "POST" && path == "/save") {
                    val bodyBytes = if (contentLength in 1..65536) {
                        val buf = ByteArray(contentLength)
                        var readTotal = 0
                        while (readTotal < contentLength) {
                            val r = input.read(buf, readTotal, contentLength - readTotal)
                            if (r <= 0) break
                            readTotal += r
                        }
                        String(buf, 0, readTotal, Charsets.UTF_8)
                    } else ""

                    val form = parseFormEncoded(bodyBytes)
                    val boxName = form["box_name"]?.trim().orEmpty().ifEmpty { "Android TV Box" }
                    val platform = form["bot_platform"]?.trim().orEmpty().ifEmpty { "telegram" }
                    val token = form["bot_token"]?.trim().orEmpty()
                    val adminIds = form["admin_ids"]?.trim().orEmpty()
                    val zaloToken = form["zalo_bot_token"]?.trim().orEmpty()
                    val zaloAdminIds = form["zalo_admin_ids"]?.trim().orEmpty()
                    val dailyLimit = form["daily_limit"]?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: prefs.dailyLimitMinutes
                    val pin = form["parent_pin"]?.trim().orEmpty()

                    if (pin.isNotEmpty() && !pin.matches(Regex("^\\d{4,8}$"))) {
                        sendResponse(sock, 200, "text/html; charset=utf-8", renderFormHtml("❌ Mã PIN phải gồm 4 đến 8 chữ số!", isError = true))
                        return
                    }

                    prefs.boxName = boxName
                    prefs.botPlatform = platform
                    if (token.isNotEmpty()) prefs.botToken = token
                    prefs.adminChatIdsRaw = adminIds
                    if (zaloToken.isNotEmpty()) prefs.zaloBotToken = zaloToken
                    prefs.zaloAdminIdsRaw = zaloAdminIds
                    prefs.dailyLimitMinutes = dailyLimit
                    if (pin.isNotEmpty()) prefs.parentPin = pin
                    prefs.serviceEnabled = true

                    onConfigSavedFromPhone("Đã cập nhật từ điện thoại ($platform): $boxName")

                    sendResponse(
                        sock,
                        200,
                        "text/html; charset=utf-8",
                        renderFormHtml(
                            "✅ Đã lưu cấu hình lên Android Box thành công! Hãy mở Telegram/Zalo nhắn /start cho bot để liên kết Admin.",
                            isError = false
                        )
                    )
                } else {
                    sendResponse(sock, 200, "text/html; charset=utf-8", renderFormHtml(null, isError = false))
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun renderFormHtml(bannerMsg: String?, isError: Boolean): String {
        val bannerHtml = if (!bannerMsg.isNullOrBlank()) {
            val bg = if (isError) "#7f1d1d" else "#14532d"
            val border = if (isError) "#ef4444" else "#22c55e"
            "<div style='background:$bg;border:1px solid $border;padding:12px 14px;border-radius:10px;margin-bottom:16px;font-size:14px;'>$bannerMsg</div>"
        } else ""

        val selTele = if (prefs.botPlatform == "telegram") "selected" else ""
        val selZalo = if (prefs.botPlatform == "zalo") "selected" else ""
        val selBoth = if (prefs.botPlatform == "both") "selected" else ""

        return """
            <!DOCTYPE html>
            <html lang="vi">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1" />
              <title>TVGuard — Cấu hình nhanh</title>
              <style>
                body { font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; background:#0f172a; color:#f8fafc; margin:0; padding:18px; }
                .card { max-width:480px; margin:0 auto; background:#1e293b; border:1px solid #334155; border-radius:16px; padding:20px; }
                h2 { margin:0 0 6px 0; color:#38bdf8; font-size:20px; }
                p.sub { margin:0 0 18px 0; color:#94a3b8; font-size:13px; }
                label { display:block; font-size:13px; color:#cbd5e1; margin:12px 0 5px 0; }
                input, select { width:100%; box-sizing:border-box; padding:12px; border-radius:10px; border:1px solid #475569; background:#0b1220; color:#f8fafc; font-size:15px; }
                input:focus, select:focus { outline:none; border-color:#38bdf8; }
                button { width:100%; margin-top:20px; padding:14px; border:none; border-radius:12px; background:#0284c7; color:#fff; font-size:16px; font-weight:700; cursor:pointer; }
                button:active { background:#0369a1; }
                .hint { font-size:12px; color:#94a3b8; margin-top:4px; }
                .section { border-top:1px solid #334155; margin-top:16px; padding-top:8px; }
              </style>
            </head>
            <body>
              <div class="card">
                <h2>🛡️ TVGuard — Cấu hình nhanh</h2>
                <p class="sub">Chọn kênh điều khiển (Telegram / Zalo / Cả hai) và dán Bot Token trực tiếp từ điện thoại.</p>
                $bannerHtml
                <form method="POST" action="/save?k=$sessionKey">
                  <label>Tên Android Box</label>
                  <input type="text" name="box_name" value="${escapeAttr(prefs.boxName)}" placeholder="VD: TV Phòng Khách" />

                  <label>Kênh điều khiển Bot</label>
                  <select name="bot_platform">
                    <option value="telegram" $selTele>Telegram Bot</option>
                    <option value="zalo" $selZalo>Zalo Bot (bot.zapps.me)</option>
                    <option value="both" $selBoth>Chạy song song cả Telegram + Zalo</option>
                  </select>

                  <div class="section">
                    <label>Telegram Bot Token (từ @BotFather)</label>
                    <input type="text" name="bot_token" value="${escapeAttr(prefs.botToken)}" placeholder="123456789:AAH..." autocomplete="off" />

                    <label>Telegram Admin Chat ID (tuỳ chọn)</label>
                    <input type="text" name="admin_ids" value="${escapeAttr(prefs.adminChatIdsRaw)}" placeholder="Để trống rồi nhắn /start cho bot" />
                  </div>

                  <div class="section">
                    <label>Zalo Bot Token (từ Zalo Bot Creator)</label>
                    <input type="text" name="zalo_bot_token" value="${escapeAttr(prefs.zaloBotToken)}" placeholder="123456:ABC-DEF..." autocomplete="off" />
                    <div class="hint">Tạo miễn phí qua OA Zalo Bot Manager trên app Zalo.</div>

                    <label>Zalo Admin ID (tuỳ chọn)</label>
                    <input type="text" name="zalo_admin_ids" value="${escapeAttr(prefs.zaloAdminIdsRaw)}" placeholder="Để trống rồi nhắn /start cho bot Zalo" />
                  </div>

                  <div class="section">
                    <label>Giới hạn xem mỗi ngày (phút, 0 = không giới hạn)</label>
                    <input type="number" name="daily_limit" value="${prefs.dailyLimitMinutes}" min="0" max="1440" />

                    <label>Mã PIN phụ huynh (4-8 chữ số)</label>
                    <input type="text" inputmode="numeric" name="parent_pin" value="${escapeAttr(prefs.parentPin)}" placeholder="1234" />
                  </div>

                  <button type="submit">💾 Lưu cấu hình lên Android Box</button>
                </form>
              </div>
            </body>
            </html>
        """.trimIndent()
    }

    private fun sendResponse(sock: Socket, statusCode: Int, contentType: String, body: String) {
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val statusText = when (statusCode) {
            200 -> "OK"
            403 -> "Forbidden"
            else -> "Error"
        }
        val header = buildString {
            append("HTTP/1.1 $statusCode $statusText\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        val out = sock.getOutputStream()
        out.write(header.toByteArray(Charsets.UTF_8))
        out.write(bodyBytes)
        out.flush()
    }

    private fun readUntilHeaderEnd(input: BufferedInputStream): String? {
        val out = ByteArrayOutputStream()
        var matched = 0
        val target = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
        while (out.size() < 16384) {
            val b = input.read()
            if (b == -1) break
            out.write(b)
            if (b.toByte() == target[matched]) {
                matched++
                if (matched == 4) {
                    return out.toString("UTF-8")
                }
            } else {
                matched = if (b.toByte() == target[0]) 1 else 0
            }
        }
        return null
    }

    private fun parseFormEncoded(raw: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        if (raw.isBlank()) return map
        for (pair in raw.split("&")) {
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val k = decode(pair.substring(0, eq))
                val v = decode(pair.substring(eq + 1))
                map[k] = v
            }
        }
        return map
    }

    private fun decode(s: String): String {
        return try {
            URLDecoder.decode(s, "UTF-8")
        } catch (_: Exception) {
            s
        }
    }

    private fun escapeAttr(s: String): String {
        return s.replace("&", "&amp;")
            .replace("\"", "&quot;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
    }

    companion object {
        private fun generateKey(): String {
            val chars = "abcdefghjkmnpqrstuvwxyz23456789"
            val rnd = SecureRandom()
            return (1..6).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
        }

        fun getLocalIpv4Address(): String? {
            return try {
                val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                // Prefer wlan / eth interfaces first
                val sorted = interfaces.sortedBy { iface ->
                    val n = iface.name.lowercase()
                    when {
                        n.startsWith("wlan") -> 0
                        n.startsWith("eth") -> 1
                        else -> 2
                    }
                }
                for (iface in sorted) {
                    if (!iface.isUp || iface.isLoopback) continue
                    for (addr in iface.inetAddresses.toList()) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                            val host = addr.hostAddress
                            if (!host.isNullOrBlank()) return host
                        }
                    }
                }
                null
            } catch (_: Exception) {
                null
            }
        }
    }
}
