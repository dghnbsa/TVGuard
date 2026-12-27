package com.tvguard.box.telegram

import android.content.Context
import com.tvguard.box.BuildConfig
import com.tvguard.box.admin.GuardDeviceAdminReceiver
import com.tvguard.box.data.GuardPrefs
import com.tvguard.box.data.ScheduleManager
import com.tvguard.box.monitor.AppBlockerCatalog
import com.tvguard.box.monitor.UsageMonitor
import com.tvguard.box.service.GuardAccessibilityService
import com.tvguard.box.update.ApkUpdater
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TelegramCommandHandler(
    private val context: Context,
    private val prefs: GuardPrefs,
    private val usageMonitor: UsageMonitor,
    private val botClient: TelegramBotClient,
    private val onPolicyChanged: () -> Unit,
    private val onShowBanner: (String) -> Unit
) {

    fun mainMenuKeyboard(): List<List<Pair<String, String>>> {
        val protectLabel = if (prefs.protectionEnabled) "🛡️ Chống gỡ: BẬT" else "🛡️ Chống gỡ: TẮT"
        val ytPkgs = AppBlockerCatalog.SHORTCUTS["youtube"].orEmpty()
        val ytBlocked = prefs.getBlockedPackages().any { it in ytPkgs }
        val ytLabel = if (ytBlocked) "✅ Mở lại YouTube" else "🚫 Chặn YouTube"
        val timerActive = prefs.timerLockAtMs > System.currentTimeMillis()
        val timerLabel = if (timerActive) "⏰ Huỷ hẹn giờ khoá" else "⏰ Hẹn 30p khoá"
        return listOf(
            listOf("📊 Trạng thái" to "cb:status", "📈 Thống kê app" to "cb:stats"),
            listOf("🔒 Khoá ngay" to "cb:lock", "🔓 Mở khoá (30p)" to "cb:unlock"),
            listOf("➕ Thêm 15 phút" to "cb:add15", timerLabel to "cb:timer_toggle"),
            listOf(ytLabel to "cb:yt_toggle", "🚫 App đang chặn" to "cb:blocked"),
            listOf("🗓 Lịch khung giờ" to "cb:schedule", protectLabel to "cb:protect_toggle"),
            listOf("📱 DS App trên Box" to "cb:apps", "❓ Hướng dẫn lệnh" to "cb:help")
        )
    }

    fun handleUpdate(token: String, update: TelegramUpdate) {
        val admins = prefs.getAdminChatIds()
        val isAuthorized = admins.contains(update.chatId) || admins.contains(update.userId)

        // First-time auto-bind if no admin Chat ID is configured yet
        if (admins.isEmpty()) {
            val cmd = update.text?.lowercase(Locale.US)?.substringBefore(" ")?.substringBefore("@")
            if (cmd == "/start" || cmd == "/bind") {
                prefs.addAdminChatId(update.chatId)
                botClient.sendMessage(
                    token,
                    update.chatId,
                    "✅ <b>Đã liên kết thành công!</b>\n" +
                        "Chat ID của bạn (<code>${update.chatId}</code>) đã được lưu làm quản trị viên của <b>${escapeHtml(prefs.boxName)}</b>.\n\n" +
                        "Chọn thao tác bên dưới:",
                    mainMenuKeyboard()
                )
                return
            }
        }

        if (!isAuthorized) {
            botClient.sendMessage(
                token,
                update.chatId,
                "⛔ Bạn không có quyền điều khiển <b>${escapeHtml(prefs.boxName)}</b>.\n" +
                    "Chat ID của bạn là: <code>${update.chatId}</code>\n" +
                    "Hãy thêm ID này vào mục Admin Chat ID trên Android Box."
            )
            return
        }

        if (update.callbackData != null) {
            handleCallback(token, update)
            return
        }

        if (!update.documentFileId.isNullOrBlank()) {
            val fileName = update.documentFileName.orEmpty()
            if (fileName.endsWith(".apk", ignoreCase = true)) {
                handleApkDocumentUpdate(token, update.chatId, update.documentFileId, fileName)
            } else {
                botClient.sendMessage(
                    token,
                    update.chatId,
                    "⚠️ Chỉ hỗ trợ cập nhật bằng file <code>.apk</code> (file vừa gửi là <code>${escapeHtml(fileName.ifEmpty { "không tên" })}</code>)."
                )
            }
            return
        }

        val text = update.text ?: return
        handleTextCommand(token, update.chatId, text)
    }

    private fun handleCallback(token: String, update: TelegramUpdate) {
        val cbId = update.callbackQueryId
        val data = update.callbackData ?: return
        val chatId = update.chatId

        when (data) {
            "cb:menu" -> {
                cbId?.let { botClient.answerCallbackQuery(token, it) }
                botClient.sendMessage(token, chatId, "📺 <b>Bảng điều khiển ${escapeHtml(prefs.boxName)}</b>", mainMenuKeyboard())
            }
            "cb:status" -> {
                cbId?.let { botClient.answerCallbackQuery(token, it, "Đang lấy trạng thái...") }
                botClient.sendMessage(token, chatId, buildStatusText(), mainMenuKeyboard())
            }
            "cb:stats" -> {
                cbId?.let { botClient.answerCallbackQuery(token, it, "Đang thống kê...") }
                botClient.sendMessage(token, chatId, buildStatsText(), mainMenuKeyboard())
            }
            "cb:lock" -> {
                prefs.overrideUntilMs = 0L
                prefs.timerLockAtMs = 0L
                prefs.timerWarned5m = false
                prefs.manualLock = true
                prefs.customLockMessage = "TV đã bị khoá từ xa bởi phụ huynh."
                onPolicyChanged()
                cbId?.let { botClient.answerCallbackQuery(token, it, "Đã khoá TV!") }
                botClient.sendMessage(token, chatId, "🔒 <b>Đã khoá ${escapeHtml(prefs.boxName)} ngay lập tức!</b>", mainMenuKeyboard())
            }
            "cb:unlock" -> {
                val msg = performUnlock(overrideMinutes = 30)
                cbId?.let { botClient.answerCallbackQuery(token, it, "Đã mở khoá TV!") }
                botClient.sendMessage(token, chatId, msg, mainMenuKeyboard())
            }
            "cb:add15" -> {
                prefs.addBonusMinutesToday(15)
                if (prefs.manualLock) prefs.manualLock = false
                onPolicyChanged()
                cbId?.let { botClient.answerCallbackQuery(token, it, "+15 phút") }
                botClient.sendMessage(token, chatId, "➕ Đã cộng thêm <b>15 phút</b> cho hôm nay.\n\n${buildQuotaSummaryLine()}", mainMenuKeyboard())
            }
            "cb:add30" -> {
                prefs.addBonusMinutesToday(30)
                if (prefs.manualLock) prefs.manualLock = false
                onPolicyChanged()
                cbId?.let { botClient.answerCallbackQuery(token, it, "+30 phút") }
                botClient.sendMessage(token, chatId, "➕ Đã cộng thêm <b>30 phút</b> cho hôm nay.\n\n${buildQuotaSummaryLine()}", mainMenuKeyboard())
            }
            "cb:timer_toggle" -> {
                if (prefs.timerLockAtMs > System.currentTimeMillis()) {
                    prefs.timerLockAtMs = 0L
                    prefs.timerWarned5m = false
                    cbId?.let { botClient.answerCallbackQuery(token, it, "Đã huỷ hẹn giờ") }
                    botClient.sendMessage(token, chatId, "⏰ <b>Đã huỷ hẹn giờ khoá TV.</b>", mainMenuKeyboard())
                } else {
                    val msg = startCountdownTimer(30)
                    cbId?.let { botClient.answerCallbackQuery(token, it, "Hẹn 30p khoá") }
                    botClient.sendMessage(token, chatId, msg, mainMenuKeyboard())
                }
            }
            "cb:schedule" -> {
                cbId?.let { botClient.answerCallbackQuery(token, it) }
                botClient.sendMessage(token, chatId, buildScheduleText(), mainMenuKeyboard())
            }
            "cb:protect_toggle" -> {
                prefs.protectionEnabled = !prefs.protectionEnabled
                val stateStr = if (prefs.protectionEnabled) "BẬT 🛡️" else "TẮT ⚠️"
                cbId?.let { botClient.answerCallbackQuery(token, it, "Chống gỡ: $stateStr") }
                botClient.sendMessage(
                    token,
                    chatId,
                    "🛡️ Chế độ chặn Cài đặt & chống gỡ app đã chuyển sang: <b>$stateStr</b>",
                    mainMenuKeyboard()
                )
            }
            "cb:yt_toggle" -> {
                val ytPkgs = AppBlockerCatalog.resolvePackages(context, "youtube")
                val currentlyBlocked = prefs.getBlockedPackages().any { it in ytPkgs }
                if (currentlyBlocked) {
                    prefs.removeBlockedPackages(ytPkgs)
                    cbId?.let { botClient.answerCallbackQuery(token, it, "Đã mở lại YouTube") }
                    botClient.sendMessage(token, chatId, "✅ <b>Đã mở chặn YouTube / SmartTube!</b>", mainMenuKeyboard())
                } else {
                    prefs.addBlockedPackages(ytPkgs)
                    cbId?.let { botClient.answerCallbackQuery(token, it, "Đã chặn YouTube") }
                    botClient.sendMessage(token, chatId, "🚫 <b>Đã CHẶN YouTube / SmartTube!</b>\nMọi lần mở YouTube sẽ lập tức bị đẩy ra màn hình chính.", mainMenuKeyboard())
                }
            }
            "cb:blocked" -> {
                cbId?.let { botClient.answerCallbackQuery(token, it) }
                botClient.sendMessage(token, chatId, buildBlockedListText(), mainMenuKeyboard())
            }
            "cb:apps" -> {
                cbId?.let { botClient.answerCallbackQuery(token, it, "Đang quét ứng dụng...") }
                botClient.sendMessage(token, chatId, buildInstalledAppsText(), mainMenuKeyboard())
            }
            "cb:help" -> {
                cbId?.let { botClient.answerCallbackQuery(token, it) }
                botClient.sendMessage(token, chatId, buildHelpText(), mainMenuKeyboard())
            }
        }
    }

    private fun handleTextCommand(token: String, chatId: Long, rawText: String) {
        val parts = rawText.trim().split(Regex("\\s+"), limit = 2)
        val cmd = parts[0].lowercase(Locale.US).substringBefore("@")
        val args = if (parts.size > 1) parts[1].trim() else ""

        when (cmd) {
            "/start", "/menu" -> {
                botClient.sendMessage(
                    token,
                    chatId,
                    "📺 <b>TVGuard — ${escapeHtml(prefs.boxName)}</b>\nChọn chức năng điều khiển bên dưới:",
                    mainMenuKeyboard()
                )
            }
            "/status" -> {
                botClient.sendMessage(token, chatId, buildStatusText(), mainMenuKeyboard())
            }
            "/stats" -> {
                botClient.sendMessage(token, chatId, buildStatsText(), mainMenuKeyboard())
            }
            "/lock" -> {
                // Smart shortcut: "/lock youtube 30" blocks that app for 30 minutes instead of locking whole TV
                val lockTokens = args.split(Regex("\\s+")).filter { it.isNotBlank() }
                if (lockTokens.size == 2) {
                    val maybeMins = lockTokens[1].toIntOrNull()
                    if (maybeMins != null && maybeMins in 1..1440) {
                        val resolved = AppBlockerCatalog.resolvePackages(context, lockTokens[0])
                        if (resolved.isNotEmpty()) {
                            handleBlockAppCommand(token, chatId, lockTokens[0], maybeMins)
                            return
                        }
                    }
                }
                prefs.overrideUntilMs = 0L
                prefs.timerLockAtMs = 0L
                prefs.timerWarned5m = false
                prefs.manualLock = true
                prefs.customLockMessage = args.ifBlank { "TV đã bị khoá từ xa bởi phụ huynh." }
                onPolicyChanged()
                botClient.sendMessage(
                    token,
                    chatId,
                    "🔒 <b>Đã khoá TV ngay lập tức!</b>\n💬 Tin nhắn hiển thị: <i>${escapeHtml(prefs.customLockMessage)}</i>",
                    mainMenuKeyboard()
                )
            }
            "/unlock" -> {
                val overrideMin = args.toIntOrNull()?.coerceIn(5, 720) ?: 30
                val msg = performUnlock(overrideMin)
                botClient.sendMessage(token, chatId, msg, mainMenuKeyboard())
            }
            "/timer" -> {
                val normalized = args.trim().lowercase(Locale.US)
                if (normalized == "off" || normalized == "cancel" || normalized == "0" || normalized == "huy") {
                    prefs.timerLockAtMs = 0L
                    prefs.timerWarned5m = false
                    botClient.sendMessage(token, chatId, "⏰ <b>Đã huỷ hẹn giờ khoá TV.</b>", mainMenuKeyboard())
                } else {
                    val mins = normalized.toIntOrNull()
                    if (mins == null || mins < 1 || mins > 720) {
                        botClient.sendMessage(
                            token,
                            chatId,
                            "⚠️ Cú pháp: <code>/timer &lt;phút&gt;</code> (1–720 phút) hoặc <code>/timer off</code>\n" +
                                "VD: <code>/timer 30</code> — cho xem đúng 30 phút rồi tự khoá màn hình (dùng được cả khi không đặt giới hạn ngày)."
                        )
                    } else {
                        val msg = startCountdownTimer(mins)
                        botClient.sendMessage(token, chatId, msg, mainMenuKeyboard())
                    }
                }
            }
            "/limit" -> {
                val mins = args.toIntOrNull()
                if (mins == null || mins < 0 || mins > 1440) {
                    botClient.sendMessage(
                        token,
                        chatId,
                        "⚠️ Cú pháp: <code>/limit &lt;số_phút&gt;</code>\nVD: <code>/limit 120</code> (2 tiếng/ngày) hoặc <code>/limit 0</code> (không giới hạn)."
                    )
                } else {
                    prefs.dailyLimitMinutes = mins
                    prefs.warned10m = false
                    prefs.warned5m = false
                    onPolicyChanged()
                    val desc = if (mins == 0) "Không giới hạn" else "$mins phút/ngày"
                    botClient.sendMessage(
                        token,
                        chatId,
                        "⏱ Đã đặt giới hạn xem mỗi ngày: <b>$desc</b>\n${buildQuotaSummaryLine()}",
                        mainMenuKeyboard()
                    )
                }
            }
            "/add" -> {
                val delta = args.toIntOrNull()
                if (delta == null || delta == 0 || delta < -600 || delta > 600) {
                    botClient.sendMessage(
                        token,
                        chatId,
                        "⚠️ Cú pháp: <code>/add &lt;số_phút&gt;</code>\nVD: <code>/add 30</code> hoặc <code>/add -15</code>"
                    )
                } else {
                    prefs.addBonusMinutesToday(delta)
                    if (delta > 0 && prefs.manualLock) prefs.manualLock = false
                    onPolicyChanged()
                    val sign = if (delta > 0) "+$delta" else "$delta"
                    botClient.sendMessage(
                        token,
                        chatId,
                        "⏱ Đã điều chỉnh <b>$sign phút</b> cho hôm nay.\n${buildQuotaSummaryLine()}",
                        mainMenuKeyboard()
                    )
                }
            }
            "/reset" -> {
                prefs.resetTodayUsage()
                prefs.manualLock = false
                onPolicyChanged()
                botClient.sendMessage(
                    token,
                    chatId,
                    "🔄 Đã đặt lại thời gian xem hôm nay về <b>0 phút</b> và mở khoá TV.",
                    mainMenuKeyboard()
                )
            }
            "/schedule" -> {
                if (args.isBlank()) {
                    botClient.sendMessage(token, chatId, buildScheduleText(), mainMenuKeyboard())
                } else {
                    val sub = args.split(Regex("\\s+"), limit = 2)
                    if (sub.size < 2) {
                        botClient.sendMessage(token, chatId, buildScheduleHelp())
                        return
                    }
                    val targetDays = ScheduleManager.parseTargetDays(sub[0])
                    val rule = ScheduleManager.parseRule(sub[1])
                    if (targetDays == null || rule == null) {
                        botClient.sendMessage(token, chatId, "❌ Định dạng lịch không hợp lệ.\n\n${buildScheduleHelp()}")
                        return
                    }
                    val schedule = prefs.getSchedule()
                    for (d in targetDays) {
                        schedule[d] = rule
                    }
                    prefs.saveSchedule(schedule)
                    onPolicyChanged()
                    botClient.sendMessage(
                        token,
                        chatId,
                        "✅ <b>Đã cập nhật lịch khung giờ!</b>\n\n${buildScheduleText()}",
                        mainMenuKeyboard()
                    )
                }
            }
            "/msg" -> {
                if (args.isBlank()) {
                    botClient.sendMessage(token, chatId, "⚠️ Cú pháp: <code>/msg &lt;nội dung hiển thị lên TV&gt;</code>")
                } else {
                    onShowBanner("💬 Phụ huynh: $args")
                    botClient.sendMessage(token, chatId, "✅ Đã hiển thị thông báo lên màn hình TV: <i>${escapeHtml(args)}</i>")
                }
            }
            "/pin" -> {
                if (!args.matches(Regex("^\\d{4,8}$"))) {
                    botClient.sendMessage(token, chatId, "⚠️ Mã PIN phải gồm 4 đến 8 chữ số. VD: <code>/pin 2580</code>")
                } else {
                    prefs.parentPin = args
                    botClient.sendMessage(token, chatId, "🔑 Đã đổi mã PIN phụ huynh trên TV thành: <code>$args</code>")
                }
            }
            "/protect" -> {
                when (args.lowercase(Locale.US)) {
                    "on", "1", "bat" -> {
                        prefs.protectionEnabled = true
                        botClient.sendMessage(token, chatId, "🛡️ Đã <b>BẬT</b> chế độ chặn mở Cài đặt & chống gỡ ứng dụng.")
                    }
                    "off", "0", "tat" -> {
                        prefs.protectionEnabled = false
                        botClient.sendMessage(token, chatId, "⚠️ Đã <b>TẮT</b> chế độ chặn mở Cài đặt & chống gỡ ứng dụng.")
                    }
                    else -> {
                        botClient.sendMessage(token, chatId, "⚠️ Cú pháp: <code>/protect on</code> hoặc <code>/protect off</code>")
                    }
                }
            }
            "/apps" -> {
                botClient.sendMessage(token, chatId, buildInstalledAppsText(), mainMenuKeyboard())
            }
            "/blocked" -> {
                botClient.sendMessage(token, chatId, buildBlockedListText(), mainMenuKeyboard())
            }
            "/block" -> {
                val tokens = args.split(Regex("\\s+")).filter { it.isNotBlank() }
                if (tokens.isEmpty()) {
                    botClient.sendMessage(
                        token,
                        chatId,
                        "⚠️ Cú pháp: <code>/block &lt;tên_app|package&gt; [số_phút]</code>\n" +
                            "VD:\n" +
                            "• <code>/block youtube</code> — Chặn YouTube vĩnh viễn\n" +
                            "• <code>/block youtube 30</code> hoặc <code>/lock youtube 30</code> — Chặn YouTube trong 30 phút\n" +
                            "• <code>/block tiktok 60</code> — Chặn TikTok trong 60 phút\n" +
                            "Hoặc gõ /apps để xem danh sách app cài trên Box."
                    )
                } else {
                    val lastAsMin = if (tokens.size >= 2) tokens.last().toIntOrNull() else null
                    val durationMin = if (lastAsMin != null && lastAsMin in 1..1440) lastAsMin else null
                    val query = if (durationMin != null) tokens.dropLast(1).joinToString(" ") else args
                    handleBlockAppCommand(token, chatId, query, durationMin)
                }
            }
            "/unblock" -> {
                if (args.isBlank()) {
                    botClient.sendMessage(
                        token,
                        chatId,
                        "⚠️ Cú pháp: <code>/unblock &lt;tên_app | package | all&gt;</code>\nVD: <code>/unblock youtube</code> hoặc <code>/unblock all</code>"
                    )
                } else if (args.equals("all", ignoreCase = true)) {
                    prefs.clearBlockedPackages()
                    botClient.sendMessage(token, chatId, "✅ <b>Đã mở chặn tất cả các ứng dụng!</b>", mainMenuKeyboard())
                } else {
                    val pkgs = AppBlockerCatalog.resolvePackages(context, args)
                    val blocked = prefs.getBlockedPackages()
                    val matched = (pkgs + blocked.filter { it.contains(args, ignoreCase = true) }).distinct()
                    if (matched.isEmpty()) {
                        botClient.sendMessage(token, chatId, "❓ Không tìm thấy app nào trong danh sách chặn khớp với <code>${escapeHtml(args)}</code>.")
                    } else {
                        prefs.removeBlockedPackages(matched)
                        botClient.sendMessage(
                            token,
                            chatId,
                            "✅ <b>Đã mở chặn:</b> <code>${escapeHtml(args)}</code>\n\n${buildBlockedListText()}",
                            mainMenuKeyboard()
                        )
                    }
                }
            }
            "/allow_uninstall" -> {
                prefs.protectionEnabled = false
                prefs.manualLock = false
                onPolicyChanged()
                val result = GuardDeviceAdminReceiver.releaseDeviceOwnerAndAdmin(context)
                botClient.sendMessage(
                    token,
                    chatId,
                    "🔓 <b>Đã mở khoá gỡ cài đặt TVGuard!</b>\n\n${escapeHtml(result)}",
                    mainMenuKeyboard()
                )
            }
            "/update" -> {
                if (args.isBlank()) {
                    val mode = if (GuardDeviceAdminReceiver.isDeviceOwner(context)) {
                        "🚀 <b>Cài ngầm tự động</b> (Device Owner)"
                    } else {
                        "📲 <b>Cài 1 chạm trên TV</b> (chưa bật Device Owner)"
                    }
                    botClient.sendMessage(
                        token,
                        chatId,
                        "⬆️ <b>Cập nhật TVGuard từ xa</b>\n\n" +
                            "• Phiên bản hiện tại: <b>v${BuildConfig.VERSION_NAME}</b>\n" +
                            "• Chế độ cài đặt: $mode\n\n" +
                            "<b>2 cách cập nhật nhanh (không cần ADB/USB):</b>\n" +
                            "1. <b>Gửi trực tiếp file <code>.apk</code></b> vào khung chat Telegram này.\n" +
                            "2. Gửi lệnh <code>/update &lt;link_https_apk&gt;</code>.",
                        mainMenuKeyboard()
                    )
                } else {
                    handleUrlUpdate(token, chatId, args.trim())
                }
            }
            "/help" -> {
                botClient.sendMessage(token, chatId, buildHelpText(), mainMenuKeyboard())
            }
            else -> {
                botClient.sendMessage(
                    token,
                    chatId,
                    "❓ Không hiểu lệnh <code>${escapeHtml(cmd)}</code>. Gõ /help hoặc bấm nút bên dưới:",
                    mainMenuKeyboard()
                )
            }
        }
    }

    private fun handleApkDocumentUpdate(token: String, chatId: Long, fileId: String, fileName: String) {
        botClient.sendMessage(token, chatId, "⏳ Đang tải <code>${escapeHtml(fileName)}</code> từ Telegram về Android Box...")
        val dest = ApkUpdater.getTempApkFile(context)
        val (dlOk, dlMsg) = botClient.downloadTelegramFile(token, fileId, dest)
        if (!dlOk) {
            botClient.sendMessage(token, chatId, "❌ $dlMsg", mainMenuKeyboard())
            return
        }
        val res = ApkUpdater.installApk(context, prefs, dest)
        val prefix = if (res.ok) "🚀" else "❌"
        botClient.sendMessage(token, chatId, "$prefix ${res.message}", mainMenuKeyboard())
    }

    private fun handleUrlUpdate(token: String, chatId: Long, url: String) {
        botClient.sendMessage(token, chatId, "⏳ Đang tải file APK từ link về Android Box...")
        val dest = ApkUpdater.getTempApkFile(context)
        val (dlOk, dlMsg) = botClient.downloadUrlToFile(url, dest)
        if (!dlOk) {
            botClient.sendMessage(token, chatId, "❌ $dlMsg", mainMenuKeyboard())
            return
        }
        val res = ApkUpdater.installApk(context, prefs, dest)
        val prefix = if (res.ok) "🚀" else "❌"
        botClient.sendMessage(token, chatId, "$prefix ${res.message}", mainMenuKeyboard())
    }

    private fun handleBlockAppCommand(token: String, chatId: Long, query: String, durationMinutes: Int?) {
        val pkgs = AppBlockerCatalog.resolvePackages(context, query)
        if (pkgs.isEmpty()) {
            botClient.sendMessage(
                token,
                chatId,
                "❌ Không tìm thấy ứng dụng khớp với <code>${escapeHtml(query)}</code>.\nGõ /apps để xem chính xác tên/package."
            )
            return
        }
        val names = pkgs.map { "${usageMonitor.getAppLabel(it)} (<code>$it</code>)" }
            .joinToString("\n• ", prefix = "• ")
        if (durationMinutes != null) {
            val lockAt = prefs.scheduleAppBlockAfter(pkgs, durationMinutes)
            val lockAtStr = SimpleDateFormat("HH:mm", Locale.US).format(Date(lockAt))
            botClient.sendMessage(
                token,
                chatId,
                "⏳ <b>Đã cho phép xem trong $durationMinutes phút</b> (tự động CHẶN lúc <b>$lockAtStr</b>):\n$names\n\n" +
                    "Hết $durationMinutes phút, ứng dụng sẽ tự động bị chặn cho tới khi bạn <code>/unblock</code> hoặc cấp thêm thời gian.",
                mainMenuKeyboard()
            )
        } else {
            prefs.addBlockedPackages(pkgs)
            botClient.sendMessage(
                token,
                chatId,
                "🚫 <b>Đã CHẶN ngay lập tức (vĩnh viễn cho tới khi /unblock):</b>\n$names\n\n" +
                    "Nếu trẻ mở ứng dụng này, TVGuard sẽ lập tức đẩy ra màn hình chính.",
                mainMenuKeyboard()
            )
        }
    }

    private fun performUnlock(overrideMinutes: Int): String {
        prefs.manualLock = false
        val sched = ScheduleManager.evaluateNow(prefs.getSchedule())
        val limitSec = prefs.getEffectiveDailyLimitSeconds()
        val overQuota = limitSec > 0 && prefs.getUsedSecondsToday() >= limitSec

        val needOverride = !sched.allowed || overQuota
        if (needOverride) {
            prefs.overrideUntilMs = System.currentTimeMillis() + overrideMinutes * 60_000L
            onPolicyChanged()
            return "🔓 <b>Đã mở khoá tạm thời $overrideMinutes phút!</b>\n" +
                "(Vì hiện đang ngoài khung giờ hoặc hết hạn mức ngày. Sau $overrideMinutes phút TV sẽ tự khoá lại.)"
        } else {
            prefs.overrideUntilMs = 0L
            onPolicyChanged()
            return "🔓 <b>Đã mở khoá ${escapeHtml(prefs.boxName)}!</b>"
        }
    }

    private fun startCountdownTimer(minutes: Int): String {
        val lockAtMs = System.currentTimeMillis() + minutes * 60_000L
        prefs.timerLockAtMs = lockAtMs
        prefs.timerWarned5m = false
        prefs.manualLock = false

        val sched = ScheduleManager.evaluateNow(prefs.getSchedule())
        val limitSec = prefs.getEffectiveDailyLimitSeconds()
        val overQuota = limitSec > 0 && prefs.getUsedSecondsToday() >= limitSec
        if (!sched.allowed || overQuota) {
            prefs.overrideUntilMs = lockAtMs
        }

        onPolicyChanged()
        val lockTimeStr = SimpleDateFormat("HH:mm", Locale.US).format(Date(lockAtMs))
        return "⏰ <b>Đã đặt hẹn giờ khoá sau $minutes phút!</b>\n" +
            "TV sẽ tự động khoá vào lúc <b>$lockTimeStr</b> (dùng <code>/timer off</code> để huỷ)."
    }

    fun buildStatusText(): String {
        val screenOn = usageMonitor.isScreenActive()
        val fgPkg = usageMonitor.getCurrentForegroundPackage()
        val fgName = usageMonitor.getAppLabel(fgPkg)
        val sched = ScheduleManager.evaluateNow(prefs.getSchedule())
        val nowMs = System.currentTimeMillis()
        val overrideLeftMin = ((prefs.overrideUntilMs - nowMs) / 60_000L).coerceAtLeast(0L)
        val timerLeftMin = if (prefs.timerLockAtMs > nowMs) ((prefs.timerLockAtMs - nowMs + 59_999L) / 60_000L) else 0L
        val timerLine = if (timerLeftMin > 0L) {
            val lockTimeStr = SimpleDateFormat("HH:mm", Locale.US).format(Date(prefs.timerLockAtMs))
            "\n            • Hẹn giờ khoá: ⏰ <b>Còn ${timerLeftMin} phút</b> (tự khoá lúc $lockTimeStr)"
        } else ""
        val isLocked = GuardAccessibilityService.isLockedState

        val lockReason = when {
            !isLocked && overrideLeftMin > 0 -> "🔓 Đang mở tạm (còn ${overrideLeftMin}p)"
            !isLocked -> "🔓 Đang mở"
            prefs.manualLock -> "🔒 Đang khoá thủ công từ xa"
            !sched.allowed -> "🔒 Khoá (Ngoài khung giờ cho phép)"
            else -> "🔒 Khoá (Hết thời gian xem trong ngày)"
        }

        val nowStr = SimpleDateFormat("HH:mm dd/MM", Locale.US).format(Date())
        val accOk = if (GuardAccessibilityService.isRunning()) "✅" else "❌"
        val adminOk = if (GuardDeviceAdminReceiver.isDeviceOwner(context)) {
            "✅ Device Owner"
        } else if (GuardDeviceAdminReceiver.isAdminActive(context)) {
            "✅ Device Admin"
        } else {
            "❌ Chưa bật"
        }

        return """
            📺 <b>${escapeHtml(prefs.boxName)}</b> (v${BuildConfig.VERSION_NAME}) — 🟢 <b>ONLINE</b> ($nowStr)
            
            • Màn hình TV: ${if (screenOn) "🟢 Đang bật" else "⚫ Đang tắt / Standby"}
            • Trạng thái khoá: <b>$lockReason</b>
            • Ứng dụng đang mở: <b>${escapeHtml(fgName)}</b>${if (!fgPkg.isNullOrBlank()) " (<code>$fgPkg</code>)" else ""}
            • ${buildQuotaSummaryLine()}$timerLine
            • Khung giờ hôm nay: ${escapeHtml(sched.activeWindowText ?: "Cả ngày")}
            • Chống gỡ app: ${if (prefs.protectionEnabled) "🛡️ BẬT" else "⚠️ TẮT"} (Trợ năng: $accOk | Admin: $adminOk)
        """.trimIndent()
    }

    private fun buildQuotaSummaryLine(): String {
        val usedSec = prefs.getUsedSecondsToday()
        val limitSec = prefs.getEffectiveDailyLimitSeconds()
        return if (limitSec <= 0L) {
            "Thời gian xem hôm nay: <b>${UsageMonitor.formatDuration(usedSec)}</b> (Không giới hạn)"
        } else {
            val remSec = (limitSec - usedSec).coerceAtLeast(0L)
            val limitMin = limitSec / 60L
            "Thời gian xem hôm nay: <b>${UsageMonitor.formatDuration(usedSec)} / ${limitMin}p</b> (Còn <b>${UsageMonitor.formatDuration(remSec)}</b>)"
        }
    }

    fun buildStatsText(): String {
        val usedSec = prefs.getUsedSecondsToday()
        val apps = usageMonitor.getTodayAppUsageList(limit = 10)
        val sb = StringBuilder()
        sb.append("📈 <b>Thống kê xem TV hôm nay (${prefs.todayKey()})</b>\n")
        sb.append("⏱ Tổng thời gian: <b>${UsageMonitor.formatDuration(usedSec)}</b>\n\n")

        if (apps.isEmpty()) {
            sb.append("<i>Chưa có dữ liệu ứng dụng hôm nay.</i>")
        } else {
            sb.append("<b>Top ứng dụng đã mở:</b>\n")
            val totalAppSec = apps.sumOf { it.seconds }.coerceAtLeast(1L)
            apps.forEachIndexed { idx, item ->
                val pct = ((item.seconds * 100L) / totalAppSec).toInt()
                sb.append("${idx + 1}. <b>${escapeHtml(item.appName)}</b> — ${UsageMonitor.formatDuration(item.seconds)} ($pct%)\n")
            }
        }
        return sb.toString().trimEnd()
    }

    private fun buildScheduleText(): String {
        val schedule = prefs.getSchedule()
        val eval = ScheduleManager.evaluateNow(schedule)
        return """
            🗓 <b>Lịch khung giờ cho phép xem TV</b>
            
            ${escapeHtml(ScheduleManager.formatScheduleSummary(schedule))}
            
            Trạng thái hiện tại: <b>${if (eval.allowed) "✅ Đang trong giờ cho phép" else "🔒 Ngoài giờ (${eval.nextAllowedText})"}</b>
            
            ${buildScheduleHelp()}
        """.trimIndent()
    }

    private fun buildScheduleHelp(): String {
        return """
            <i>Đổi lịch nhanh:</i>
            • <code>/schedule weekday 18:00-21:00</code> (T2-T6)
            • <code>/schedule weekend 08:00-11:30,14:00-21:00</code> (T7-CN)
            • <code>/schedule daily all</code> (Mở cả ngày)
            • <code>/schedule mon off</code> (Khoá cả Thứ 2)
        """.trimIndent()
    }

    private fun buildBlockedListText(): String {
        val blocked = prefs.getBlockedPackages().sorted()
        val pendingLocks = prefs.getAppLockAtMap().entries.sortedBy { it.value }
        val now = System.currentTimeMillis()
        val timeFmt = SimpleDateFormat("HH:mm", Locale.US)

        if (blocked.isEmpty() && pendingLocks.isEmpty()) {
            return "✅ <b>Hiện không có ứng dụng nào bị chặn hay giới hạn thời gian.</b>\n\n" +
                "<i>Ví dụ:</i>\n" +
                "• <code>/block youtube</code> — Chặn YouTube ngay\n" +
                "• <code>/lock youtube 30</code> hoặc <code>/block youtube 30</code> — Cho xem YouTube 30 phút rồi tự chặn"
        }

        val sb = StringBuilder()
        if (pendingLocks.isNotEmpty()) {
            sb.append("⏳ <b>App đang đếm ngược (hết giờ sẽ tự chặn):</b>\n")
            pendingLocks.forEachIndexed { idx, (pkg, lockAt) ->
                val label = usageMonitor.getAppLabel(pkg)
                val display = if (label != pkg) "<b>${escapeHtml(label)}</b> (<code>$pkg</code>)" else "<code>$pkg</code>"
                val remMin = ((lockAt - now + 59_999L) / 60_000L).coerceAtLeast(1L)
                sb.append("${idx + 1}. $display — còn <b>${remMin}p</b> (tự chặn lúc ${timeFmt.format(Date(lockAt))})\n")
            }
            sb.append("\n")
        }

        if (blocked.isNotEmpty()) {
            sb.append("🚫 <b>App đang bị chặn (${blocked.size}):</b>\n")
            blocked.forEachIndexed { idx, pkg ->
                val label = usageMonitor.getAppLabel(pkg)
                val display = if (label != pkg) "<b>${escapeHtml(label)}</b> (<code>$pkg</code>)" else "<code>$pkg</code>"
                sb.append("${idx + 1}. $display\n")
            }
            sb.append("\n")
        }

        sb.append("<i>Mở chặn:</i> <code>/unblock youtube</code> | <i>Cấp thêm giờ:</i> <code>/lock youtube 30</code>")
        return sb.toString().trimEnd()
    }

    private fun buildInstalledAppsText(): String {
        val apps = AppBlockerCatalog.listInstalledLaunchableApps(context)
        val blocked = prefs.getBlockedPackages()
        val pending = prefs.getAppLockAtMap().keys
        if (apps.isEmpty()) {
            return "<i>Không tìm thấy ứng dụng nào trên Android Box.</i>"
        }
        val sb = StringBuilder("📱 <b>Ứng dụng đang cài trên Box (${apps.size}):</b>\n\n")
        apps.take(40).forEach { app ->
            val icon = when {
                app.packageName in blocked -> "🚫"
                app.packageName in pending -> "⏳"
                else -> "✅"
            }
            sb.append("$icon <b>${escapeHtml(app.appName)}</b> — <code>${app.packageName}</code>\n")
        }
        if (apps.size > 40) {
            sb.append("\n<i>...và ${apps.size - 40} ứng dụng khác.</i>")
        }
        sb.append("\n\n<i>Chặn ngay:</i> <code>/block &lt;app&gt;</code> | <i>Cho xem X phút rồi chặn:</i> <code>/lock &lt;app&gt; 30</code>")
        return sb.toString().trimEnd()
    }

    private fun buildHelpText(): String {
        return """
            ❓ <b>Danh sách lệnh TVGuard</b>
            
            • /menu — Mở bảng điều khiển nút bấm
            • /status — Xem trạng thái Online, app đang mở &amp; giờ còn lại
            • /stats — Xem thống kê các app đã xem hôm nay
            • <code>/lock [tin nhắn]</code> — Khoá TV ngay (hoặc <code>/lock youtube 30</code>: cho xem YouTube 30p rồi tự chặn)
            • <code>/unlock [số_phút]</code> — Mở khoá TV (mặc định mở tạm 30p nếu hết giờ)
            • <code>/timer &lt;phút|off&gt;</code> — Hẹn giờ tự khoá TV sau X phút (dùng được cả khi không giới hạn ngày)
            • <code>/limit &lt;phút&gt;</code> — Đặt giới hạn ngày (0 = không giới hạn)
            • <code>/add &lt;phút&gt;</code> — Cộng/trừ thêm phút hôm nay (VD: <code>/add 30</code>)
            • /reset — Đặt lại đồng hồ hôm nay về 0
            • /schedule — Xem &amp; chỉnh lịch khung giờ theo thứ
            • /apps — Xem danh sách app đang cài trên Box
            • <code>/block &lt;app&gt; [phút]</code> — Chặn ngay (<code>/block youtube</code>) hoặc cho xem X phút rồi tự chặn (<code>/block youtube 30</code>)
            • <code>/unblock &lt;app|all&gt;</code> — Mở chặn &amp; huỷ hẹn giờ chặn app
            • /blocked — Xem danh sách app đang bị chặn &amp; app đang đếm ngược
            • <code>/msg &lt;nội dung&gt;</code> — Hiện thông báo lên màn hình TV
            • <code>/pin &lt;4-8 số&gt;</code> — Đổi mã PIN mở khoá trên TV
            • <code>/protect on|off</code> — Bật/tắt chặn mở Cài đặt &amp; gỡ app
            • <code>/update [link_apk]</code> — Cập nhật từ xa (hoặc thả thẳng file <code>.apk</code> vào chat)
            • /allow_uninstall — Gỡ quyền Device Owner / Device Admin để gỡ app TVGuard
        """.trimIndent()
    }

    private fun escapeHtml(s: String): String {
        return s.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
    }
}
