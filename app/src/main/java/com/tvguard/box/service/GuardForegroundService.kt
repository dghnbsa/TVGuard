package com.tvguard.box.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.tvguard.box.BuildConfig
import com.tvguard.box.R
import com.tvguard.box.TVGuardApp
import com.tvguard.box.admin.GuardDeviceAdminReceiver
import com.tvguard.box.data.GuardPrefs
import com.tvguard.box.data.ScheduleManager
import com.tvguard.box.lock.LockOverlayManager
import com.tvguard.box.monitor.UsageMonitor
import com.tvguard.box.telegram.TelegramBotClient
import com.tvguard.box.telegram.TelegramCommandHandler
import com.tvguard.box.ui.LockActivity
import com.tvguard.box.ui.MainActivity
import com.tvguard.box.zalo.ZaloBotClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class GuardForegroundService : Service() {

    companion object {
        private const val NOTIF_ID = 1001
        private const val AUTO_SLEEP_AFTER_LOCK_MS = 5 * 60_000L
        private const val ACTION_START = "com.tvguard.box.ACTION_START"
        private const val ACTION_REEVALUATE = "com.tvguard.box.ACTION_REEVALUATE"
        private const val ACTION_REASSERT_LOCK = "com.tvguard.box.ACTION_REASSERT_LOCK"
        private const val ACTION_NOTIFY_TAMPER = "com.tvguard.box.ACTION_NOTIFY_TAMPER"
        private const val ACTION_NOTIFY_BLOCKED_APP = "com.tvguard.box.ACTION_NOTIFY_BLOCKED_APP"
        private const val EXTRA_FROM_BOOT = "extra_from_boot"
        private const val EXTRA_FROM_UPDATE = "extra_from_update"
        private const val EXTRA_MESSAGE = "extra_message"
        private const val EXTRA_PACKAGE = "extra_package"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var telegramConnected: Boolean = false
            private set

        @Volatile
        var lastTelegramError: String = ""
            private set

        @Volatile
        var zaloConnected: Boolean = false
            private set

        @Volatile
        var lastZaloError: String = ""
            private set

        fun start(context: Context, fromBoot: Boolean = false, fromUpdate: Boolean = false) {
            val intent = Intent(context, GuardForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_FROM_BOOT, fromBoot)
                putExtra(EXTRA_FROM_UPDATE, fromUpdate)
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Exception) {
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, GuardForegroundService::class.java))
        }

        fun requestReevaluate(context: Context) {
            if (!isRunning) return
            val intent = Intent(context, GuardForegroundService::class.java).apply {
                action = ACTION_REEVALUATE
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
            }
        }

        fun requestReassertLock(context: Context) {
            if (!isRunning) return
            val intent = Intent(context, GuardForegroundService::class.java).apply {
                action = ACTION_REASSERT_LOCK
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
            }
        }

        fun notifyTamperAttempt(context: Context, message: String) {
            val intent = Intent(context, GuardForegroundService::class.java).apply {
                action = ACTION_NOTIFY_TAMPER
                putExtra(EXTRA_MESSAGE, message)
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Exception) {
            }
        }

        fun notifyBlockedAppAttempt(context: Context, packageName: String) {
            val intent = Intent(context, GuardForegroundService::class.java).apply {
                action = ACTION_NOTIFY_BLOCKED_APP
                putExtra(EXTRA_PACKAGE, packageName)
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Exception) {
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var prefs: GuardPrefs
    private lateinit var usageMonitor: UsageMonitor
    private lateinit var lockOverlay: LockOverlayManager
    private lateinit var botClient: TelegramBotClient
    private lateinit var zaloClient: ZaloBotClient
    private lateinit var commandHandler: TelegramCommandHandler

    private var monitorJob: Job? = null
    private var pollingJob: Job? = null
    private var zaloPollingJob: Job? = null
    private var currentlyLocked: Boolean = false
    private var lockedSinceMs: Long = 0L
    private var autoSleptForCurrentLock: Boolean = false
    private var lastAutoLockReason: String = ""
    private var lastBlockedNotifyMs: Long = 0L
    private var lastScreenOnState: Boolean = true
    private var lastTvWakeNotifyMs: Long = 0L
    private var lastTvSleepNotifyMs: Long = 0L

    private var lastHdmiPlugged: Boolean? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> {
                    lastScreenOnState = true
                    onTvWokeUp()
                }
                Intent.ACTION_SCREEN_OFF -> {
                    lastScreenOnState = false
                    onTvTurnedOff()
                }
                "android.media.action.HDMI_AUDIO_PLUG" -> {
                    val state = intent.getIntExtra("state", -1)
                    if (state == 1) {
                        val wasUnplugged = lastHdmiPlugged == false
                        lastHdmiPlugged = true
                        if (wasUnplugged) {
                            onTvWokeUp()
                        }
                    } else if (state == 0) {
                        val wasPlugged = lastHdmiPlugged == true
                        lastHdmiPlugged = false
                        if (wasPlugged) {
                            onTvTurnedOff()
                        }
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        prefs = GuardPrefs(this)
        usageMonitor = UsageMonitor(this, prefs)
        botClient = TelegramBotClient()
        zaloClient = ZaloBotClient()

        GuardDeviceAdminReceiver.enforceDeviceOwnerProtections(this)

        lockOverlay = LockOverlayManager(
            context = this,
            onParentPinVerified = {
                prefs.manualLock = false
                prefs.overrideUntilMs = System.currentTimeMillis() + 30 * 60_000L
                prefs.parentSessionUnlockedUntilMs = System.currentTimeMillis() + 10 * 60_000L
                currentlyLocked = false
                lockedSinceMs = 0L
                autoSleptForCurrentLock = false
                GuardAccessibilityService.isLockedState = false
                LockActivity.dismissIfOpen()
                sendAlertToAdmins("🔑 Phụ huynh vừa mở khoá <b>${prefs.boxName}</b> trực tiếp trên TV bằng mã PIN (mở tạm 30 phút).")
            },
            pinValidator = { input -> input == prefs.parentPin }
        )

        commandHandler = TelegramCommandHandler(
            context = this,
            prefs = prefs,
            usageMonitor = usageMonitor,
            botClient = botClient,
            onPolicyChanged = {
                serviceScope.launch { evaluatePolicyAndEnforce(notifyOnAutoLock = false) }
            },
            onShowBanner = { msg ->
                lockOverlay.showBannerMessage(msg, durationMs = 12_000L, isWarning = false)
            }
        )

        lastScreenOnState = usageMonitor.isScreenActive()
        try {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction("android.media.action.HDMI_AUDIO_PLUG")
            }
            registerReceiver(screenReceiver, filter)
        } catch (_: Exception) {
        }

        startForegroundWithType(buildNotification("Đang giám sát Android Box..."))
        startMonitorLoop()
        startTelegramPollingLoop()
        startZaloPollingLoop()
    }

    private fun onTvWokeUp() {
        val now = System.currentTimeMillis()
        if (currentlyLocked) {
            // Restart 5-minute auto-sleep countdown if TV is woken up while still locked
            lockedSinceMs = now
            autoSleptForCurrentLock = false
        }
        if (now - lastTvWakeNotifyMs < 60_000L) return
        lastTvWakeNotifyMs = now
        val timeStr = SimpleDateFormat("HH:mm", Locale.US).format(Date(now))
        val lockNote = if (currentlyLocked) "\n🔒 TV hiện đang ở trạng thái <b>KHOÁ</b> (sẽ tự tắt sau 5 phút nếu không mở khoá)." else ""
        val usedStr = UsageMonitor.formatDuration(prefs.getUsedSecondsToday())
        sendAlertToAdmins("📺 <b>${prefs.boxName}</b> vừa được <b>MỞ LÊN</b> lúc <b>$timeStr</b>!\n⏱ Đã xem hôm nay: <b>$usedStr</b>$lockNote")
    }

    private fun onTvTurnedOff() {
        val now = System.currentTimeMillis()
        if (now - lastTvSleepNotifyMs < 60_000L) return
        lastTvSleepNotifyMs = now
        val timeStr = SimpleDateFormat("HH:mm", Locale.US).format(Date(now))
        val usedStr = UsageMonitor.formatDuration(prefs.getUsedSecondsToday())
        val timerRem = prefs.timerRemainingSec
        val timerNote = if (timerRem > 0L) "\n⏰ Hẹn giờ khoá đã tạm dừng ở mốc còn <b>${UsageMonitor.formatDuration(timerRem)}</b>." else ""
        sendAlertToAdmins("⚫ <b>${prefs.boxName}</b> vừa được <b>TẮT / NGỦ</b> lúc <b>$timeStr</b>.\n⏱ Tổng thời gian đã xem hôm nay: <b>$usedStr</b>$timerNote")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val fromBoot = intent.getBooleanExtra(EXTRA_FROM_BOOT, false)
                val fromUpdate = intent.getBooleanExtra(EXTRA_FROM_UPDATE, false)
                if (fromUpdate) {
                    sendAlertToAdmins("✅ <b>${prefs.boxName}</b> đã cập nhật thành công lên bản <b>v${BuildConfig.VERSION_NAME}</b> và đã Online!")
                } else if (fromBoot) {
                    sendAlertToAdmins("🟢 <b>${prefs.boxName}</b> vừa khởi động và kết nối lại (Online).")
                }
            }
            ACTION_REEVALUATE -> {
                serviceScope.launch { evaluatePolicyAndEnforce(notifyOnAutoLock = false) }
            }
            ACTION_REASSERT_LOCK -> {
                serviceScope.launch {
                    if (currentlyLocked) {
                        evaluatePolicyAndEnforce(notifyOnAutoLock = false, forceShow = true)
                    }
                }
            }
            ACTION_NOTIFY_TAMPER -> {
                val msg = intent.getStringExtra(EXTRA_MESSAGE)
                if (!msg.isNullOrBlank()) {
                    sendAlertToAdmins("📺 <b>${prefs.boxName}</b>\n$msg")
                }
            }
            ACTION_NOTIFY_BLOCKED_APP -> {
                val pkg = intent.getStringExtra(EXTRA_PACKAGE)
                if (!pkg.isNullOrBlank()) {
                    handleBlockedAppDetected(pkg)
                }
            }
        }
        return START_STICKY
    }

    private val warnedAppLock5m = mutableSetOf<String>()

    private fun handleBlockedAppDetected(pkg: String) {
        val label = usageMonitor.getAppLabel(pkg)
        val now = System.currentTimeMillis()
        lockOverlay.showBannerMessage("🚫 Ứng dụng $label đã bị phụ huynh chặn!", durationMs = 6_000L, isWarning = true)
        if (now - lastBlockedNotifyMs > 60_000L) {
            lastBlockedNotifyMs = now
            sendAlertToAdmins("🚫 <b>${prefs.boxName}</b>: Đã chặn mở ứng dụng <b>$label</b> (<code>$pkg</code>).")
        }
    }

    private fun startForegroundWithType(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, TVGuardApp.CHANNEL_ID)
            .setContentTitle("TVGuard — ${prefs.boxName}")
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_tvguard)
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
    }

    private fun startMonitorLoop() {
        monitorJob?.cancel()
        monitorJob = serviceScope.launch {
            val tickSeconds = 3L
            while (isActive) {
                try {
                    val screenOn = usageMonitor.isScreenActive()
                    if (screenOn && !lastScreenOnState) {
                        lastScreenOnState = true
                        onTvWokeUp()
                    } else if (!screenOn && lastScreenOnState) {
                        lastScreenOnState = false
                        onTvTurnedOff()
                    }
                    val fgPkg = usageMonitor.getCurrentForegroundPackage()

                    // Decrement active TV countdown timer ONLY when screen is ON and TV is unlocked
                    if (screenOn && !currentlyLocked && prefs.timerRemainingSec > 0L) {
                        val nextRem = (prefs.timerRemainingSec - tickSeconds).coerceAtLeast(0L)
                        prefs.timerRemainingSec = nextRem
                    }

                    if (screenOn && !currentlyLocked && !fgPkg.isNullOrBlank() && fgPkg != packageName) {
                        if (fgPkg in prefs.getBlockedPackages()) {
                            kickToHome()
                            handleBlockedAppDetected(fgPkg)
                        } else {
                            prefs.addUsageTick(tickSeconds, fgPkg)
                            // Decrement per-app active watch timer ONLY while this app is open on screen
                            val appRemSec = prefs.tickAppRemainingSeconds(fgPkg, tickSeconds)
                            if (appRemSec == 0L) {
                                warnedAppLock5m.remove(fgPkg)
                                val label = usageMonitor.getAppLabel(fgPkg)
                                kickToHome()
                                lockOverlay.showBannerMessage("🚫 Hết giờ xem $label! Ứng dụng đã bị chặn.", 8_000L, isWarning = true)
                                sendAlertToAdmins("🚫 <b>${prefs.boxName}</b>: Đã hết thời gian xem <b>$label</b>! Đã tự động CHẶN ứng dụng này.")
                            } else if (appRemSec != null && appRemSec in 1L..300L && fgPkg !in warnedAppLock5m) {
                                warnedAppLock5m.add(fgPkg)
                                val remMin = ((appRemSec + 59L) / 60L).coerceAtLeast(1L)
                                val label = usageMonitor.getAppLabel(fgPkg)
                                lockOverlay.showBannerMessage("⏳ $label chỉ còn $remMin phút nữa sẽ bị chặn!", 10_000L, isWarning = true)
                            }
                        }
                    }

                    evaluatePolicyAndEnforce(notifyOnAutoLock = true)
                    checkWarnings(screenOn)
                    checkAutoSleepAfterLock(screenOn)
                } catch (_: Exception) {
                }
                delay(tickSeconds * 1000L)
            }
        }
    }

    private fun kickToHome() {
        val accOk = GuardAccessibilityService.requestGoHome()
        if (!accOk) {
            try {
                val home = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(home)
            } catch (_: Exception) {
            }
        }
    }

    private fun checkAutoSleepAfterLock(screenOn: Boolean) {
        if (!currentlyLocked || !screenOn || autoSleptForCurrentLock || lockedSinceMs <= 0L) return
        val elapsed = System.currentTimeMillis() - lockedSinceMs
        if (elapsed >= AUTO_SLEEP_AFTER_LOCK_MS) {
            autoSleptForCurrentLock = true
            val slept = GuardDeviceAdminReceiver.lockDeviceNow(this) || GuardAccessibilityService.requestLockScreen()
            if (slept) {
                sendAlertToAdmins("💤 <b>${prefs.boxName}</b> đã tự động tắt màn hình / ngủ sau 5 phút bị khoá không có thao tác mở khoá.")
            } else {
                sendAlertToAdmins("⚠️ <b>${prefs.boxName}</b> đã bị khoá quá 5 phút nhưng chưa thể tự tắt màn hình (cần bật quyền Device Admin hoặc Trợ năng).")
            }
        }
    }

    private fun evaluatePolicyAndEnforce(notifyOnAutoLock: Boolean, forceShow: Boolean = false) {
        val nowMs = System.currentTimeMillis()
        var timerExpiredNow = false
        if (prefs.timerRemainingSec == 0L) {
            prefs.timerRemainingSec = -1L
            prefs.timerWarned5m = false
            prefs.overrideUntilMs = 0L
            prefs.manualLock = true
            prefs.customLockMessage = "Đã hết thời gian hẹn giờ xem TV."
            timerExpiredNow = true
        }

        val hasOverride = (nowMs < prefs.overrideUntilMs) || (prefs.timerRemainingSec > 0L)
        val schedEval = ScheduleManager.evaluateNow(prefs.getSchedule())
        val usedSec = prefs.getUsedSecondsToday()
        val limitSec = prefs.getEffectiveDailyLimitSeconds()
        val overDailyLimit = limitSec > 0L && usedSec >= limitSec

        var shouldLock = false
        var title = ""
        var message = ""
        var subInfo = ""
        var autoReasonKey = ""

        if (prefs.manualLock) {
            shouldLock = true
            title = if (timerExpiredNow) "Hết thời gian hẹn giờ" else "TV đã bị khoá từ xa"
            message = prefs.customLockMessage.ifBlank { "Phụ huynh đã khoá Android Box." }
            subInfo = "Mở bằng Telegram hoặc mã PIN. Tự tắt TV/Box sau 5 phút nếu không mở khoá."
            autoReasonKey = if (timerExpiredNow) "timer" else "manual"
        } else if (!hasOverride && !schedEval.allowed) {
            shouldLock = true
            title = "Ngoài khung giờ xem TV"
            message = "Hiện tại không phải khung giờ được phép xem TV."
            subInfo = "Khung giờ tiếp theo: ${schedEval.nextAllowedText} • Tự tắt TV/Box sau 5 phút."
            autoReasonKey = "schedule"
        } else if (!hasOverride && overDailyLimit) {
            shouldLock = true
            title = "Hết thời gian xem TV hôm nay"
            val limitMin = limitSec / 60L
            message = "Bạn đã xem đủ $limitMin phút trong ngày hôm nay."
            subInfo = "Nhờ phụ huynh cấp thêm giờ qua Telegram • Tự tắt TV/Box sau 5 phút."
            autoReasonKey = "quota"
        }

        if (shouldLock) {
            val newlyLocked = !currentlyLocked
            currentlyLocked = true
            if (newlyLocked || lockedSinceMs <= 0L) {
                lockedSinceMs = nowMs
                autoSleptForCurrentLock = false
            }
            GuardAccessibilityService.isLockedState = true

            if (newlyLocked || forceShow || !lockOverlay.isShowing) {
                GuardAccessibilityService.requestGoHome()
                if (lockOverlay.canDrawOverlays()) {
                    lockOverlay.showLock(title, message, subInfo)
                } else {
                    val i = Intent(this, LockActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        putExtra(LockActivity.EXTRA_TITLE, title)
                        putExtra(LockActivity.EXTRA_MESSAGE, message)
                        putExtra(LockActivity.EXTRA_SUBINFO, subInfo)
                    }
                    try {
                        startActivity(i)
                    } catch (_: Exception) {
                    }
                }
            }

            if (newlyLocked && notifyOnAutoLock && autoReasonKey != "manual" && autoReasonKey != lastAutoLockReason) {
                lastAutoLockReason = autoReasonKey
                sendAlertToAdmins(
                    "🔒 <b>${prefs.boxName} đã tự động KHOÁ!</b>\n" +
                        "Lý do: <b>$title</b>\n" +
                        "$message\n" +
                        "💤 Sẽ tự tắt TV/Box sau 5 phút nếu không mở khoá."
                )
            }
        } else {
            if (currentlyLocked || lockOverlay.isShowing) {
                currentlyLocked = false
                lockedSinceMs = 0L
                autoSleptForCurrentLock = false
                lastAutoLockReason = ""
                GuardAccessibilityService.isLockedState = false
                lockOverlay.hideLock()
                LockActivity.dismissIfOpen()
            }
        }
    }

    private fun checkWarnings(screenOn: Boolean) {
        if (!screenOn || currentlyLocked) return
        val nowMs = System.currentTimeMillis()

        // Active TV timer 5-minute warning
        val timerRemSec = prefs.timerRemainingSec
        if (timerRemSec in 1L..300L && !prefs.timerWarned5m) {
            val timerRemMin = ((timerRemSec + 59L) / 60L).coerceAtLeast(1L)
            prefs.timerWarned5m = true
            lockOverlay.showBannerMessage("⏰ Hẹn giờ: chỉ còn $timerRemMin phút nữa TV sẽ tự khoá!", 12_000L, isWarning = true)
            sendAlertToAdmins("⏰ <b>${prefs.boxName}</b>: Hẹn giờ chỉ còn <b>$timerRemMin phút</b> nữa sẽ tự khoá!")
        }

        if (nowMs < prefs.overrideUntilMs || timerRemSec > 0L) return

        val limitSec = prefs.getEffectiveDailyLimitSeconds()
        if (limitSec <= 0L) return

        val remSec = (limitSec - prefs.getUsedSecondsToday()).coerceAtLeast(0L)
        val remMin = remSec / 60L

        if (remMin in 6..10 && !prefs.warned10m) {
            prefs.warned10m = true
            lockOverlay.showBannerMessage("⏳ Còn khoảng $remMin phút xem TV hôm nay!", 10_000L, isWarning = true)
            sendAlertToAdmins("⏳ <b>${prefs.boxName}</b> chỉ còn khoảng <b>$remMin phút</b> xem TV hôm nay.")
        } else if (remMin in 1..5 && !prefs.warned5m) {
            prefs.warned5m = true
            lockOverlay.showBannerMessage("⚠️ Chỉ còn $remMin phút nữa TV sẽ tự động khoá!", 12_000L, isWarning = true)
            sendAlertToAdmins("⚠️ <b>${prefs.boxName}</b> chỉ còn <b>$remMin phút</b> nữa sẽ tự động khoá!")
        }
    }

    private fun startTelegramPollingLoop() {
        pollingJob?.cancel()
        pollingJob = serviceScope.launch {
            var announcedOnline = false
            var offlineSinceMs = 0L
            var backoffMs = 3_000L

            while (isActive) {
                if (!prefs.isTelegramEnabled()) {
                    telegramConnected = false
                    lastTelegramError = ""
                    delay(5_000L)
                    continue
                }
                val token = prefs.botToken
                if (token.isBlank()) {
                    telegramConnected = false
                    lastTelegramError = "Chưa nhập Telegram Bot Token"
                    delay(5_000L)
                    continue
                }

                try {
                    val pollTimeout = if (!announcedOnline) 0 else 25
                    val updates = botClient.getUpdates(token, prefs.telegramOffset, timeoutSec = pollTimeout)
                    telegramConnected = true
                    lastTelegramError = ""
                    backoffMs = 3_000L

                    val now = System.currentTimeMillis()
                    val reconnectedAfterOffline = offlineSinceMs > 0L && (now - offlineSinceMs) >= 90_000L
                    offlineSinceMs = 0L

                    if (!announcedOnline || reconnectedAfterOffline) {
                        announcedOnline = true
                        val timeStr = SimpleDateFormat("HH:mm", Locale.US).format(Date(now))
                        val usedStr = UsageMonitor.formatDuration(prefs.getUsedSecondsToday())
                        val statusMsg = if (reconnectedAfterOffline) {
                            "🟢 <b>${prefs.boxName}</b> vừa kết nối <b>ONLINE</b> trở lại lúc <b>$timeStr</b>!\n⏱ Đã xem hôm nay: <b>$usedStr</b>"
                        } else {
                            "🟢 <b>${prefs.boxName}</b> (v${BuildConfig.VERSION_NAME}) đã <b>ONLINE</b> lúc <b>$timeStr</b> và sẵn sàng giám sát.\n⏱ Đã xem hôm nay: <b>$usedStr</b>"
                        }
                        sendAlertToTelegramAdmins(statusMsg)
                    }

                    for (upd in updates) {
                        prefs.telegramOffset = upd.updateId + 1
                        try {
                            commandHandler.handleUpdate(token, upd)
                        } catch (_: Exception) {
                        }
                    }
                } catch (e: Exception) {
                    telegramConnected = false
                    lastTelegramError = e.message ?: "Mất kết nối Telegram"
                    if (offlineSinceMs == 0L) {
                        offlineSinceMs = System.currentTimeMillis()
                    }
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(15_000L)
                }
            }
        }
    }

    private fun startZaloPollingLoop() {
        zaloPollingJob?.cancel()
        zaloPollingJob = serviceScope.launch {
            var announcedOnline = false
            var clearedWebhook = false
            var offlineSinceMs = 0L
            var backoffMs = 3_000L

            while (isActive) {
                if (!prefs.isZaloEnabled()) {
                    zaloConnected = false
                    lastZaloError = ""
                    delay(5_000L)
                    continue
                }
                val token = prefs.zaloBotToken
                if (token.isBlank()) {
                    zaloConnected = false
                    lastZaloError = "Chưa nhập Zalo Bot Token"
                    delay(5_000L)
                    continue
                }

                try {
                    if (!clearedWebhook) {
                        zaloClient.deleteWebhook(token)
                        clearedWebhook = true
                    }
                    val pollTimeout = if (!announcedOnline) 1 else 25
                    val updates = zaloClient.getUpdates(token, timeoutSec = pollTimeout)
                    zaloConnected = true
                    lastZaloError = ""
                    backoffMs = 3_000L

                    val now = System.currentTimeMillis()
                    val reconnectedAfterOffline = offlineSinceMs > 0L && (now - offlineSinceMs) >= 90_000L
                    offlineSinceMs = 0L

                    if (!announcedOnline || reconnectedAfterOffline) {
                        announcedOnline = true
                        val timeStr = SimpleDateFormat("HH:mm", Locale.US).format(Date(now))
                        val usedStr = UsageMonitor.formatDuration(prefs.getUsedSecondsToday())
                        val statusMsg = if (reconnectedAfterOffline) {
                            "🟢 ${prefs.boxName} vừa kết nối ONLINE trở lại lúc $timeStr!\n⏱ Đã xem hôm nay: $usedStr"
                        } else {
                            "🟢 ${prefs.boxName} (v${BuildConfig.VERSION_NAME}) đã ONLINE trên Zalo lúc $timeStr và sẵn sàng giám sát.\n⏱ Đã xem hôm nay: $usedStr"
                        }
                        sendAlertToZaloAdmins(statusMsg)
                    }

                    for (upd in updates) {
                        try {
                            commandHandler.handleZaloUpdate(token, zaloClient, upd)
                        } catch (_: Exception) {
                        }
                    }
                } catch (e: Exception) {
                    zaloConnected = false
                    lastZaloError = e.message ?: "Mất kết nối Zalo Bot"
                    if (offlineSinceMs == 0L) {
                        offlineSinceMs = System.currentTimeMillis()
                    }
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(15_000L)
                }
            }
        }
    }

    private fun sendAlertToAdmins(htmlMessage: String) {
        if (prefs.isTelegramEnabled()) {
            sendAlertToTelegramAdmins(htmlMessage)
        }
        if (prefs.isZaloEnabled()) {
            sendAlertToZaloAdmins(htmlMessage)
        }
    }

    private fun sendAlertToTelegramAdmins(htmlMessage: String) {
        val token = prefs.botToken
        val admins = prefs.getAdminChatIds()
        if (token.isBlank() || admins.isEmpty()) return
        serviceScope.launch {
            for (chatId in admins) {
                var waitMs = 3_000L
                for (attempt in 1..6) {
                    if (botClient.sendMessage(token, chatId, htmlMessage, commandHandler.mainMenuKeyboard())) {
                        break
                    }
                    if (attempt < 6) {
                        delay(waitMs)
                        waitMs = (waitMs + 3_000L).coerceAtMost(12_000L)
                    }
                }
            }
        }
    }

    private fun sendAlertToZaloAdmins(htmlMessage: String) {
        val token = prefs.zaloBotToken
        val admins = prefs.getZaloAdminIds()
        if (token.isBlank() || admins.isEmpty()) return
        serviceScope.launch {
            for (chatId in admins) {
                var waitMs = 3_000L
                for (attempt in 1..6) {
                    if (zaloClient.sendMessage(token, chatId, htmlMessage)) {
                        break
                    }
                    if (attempt < 6) {
                        delay(waitMs)
                        waitMs = (waitMs + 3_000L).coerceAtMost(12_000L)
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {
        }
        isRunning = false
        telegramConnected = false
        zaloConnected = false
        lockOverlay.hideLock()
        GuardAccessibilityService.isLockedState = false
        serviceScope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
