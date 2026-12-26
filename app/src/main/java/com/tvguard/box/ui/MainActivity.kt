package com.tvguard.box.ui

import android.Manifest
import android.app.AlertDialog
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.tvguard.box.R
import com.tvguard.box.admin.GuardDeviceAdminReceiver
import com.tvguard.box.data.GuardPrefs
import com.tvguard.box.data.ScheduleManager
import com.tvguard.box.monitor.UsageMonitor
import com.tvguard.box.service.GuardAccessibilityService
import com.tvguard.box.service.GuardForegroundService
import com.tvguard.box.setup.LocalSetupServer
import com.tvguard.box.setup.QrCodeHelper
import com.tvguard.box.telegram.TelegramBotClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: GuardPrefs
    private lateinit var usageMonitor: UsageMonitor
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private lateinit var tvServiceBadge: TextView
    private lateinit var tvLiveStatus: TextView
    private lateinit var tvActionResult: TextView
    private lateinit var ivQrSetup: ImageView
    private lateinit var tvQrUrl: TextView
    private lateinit var etBoxName: EditText
    private lateinit var etBotToken: EditText
    private lateinit var etAdminIds: EditText
    private lateinit var etDailyLimit: EditText
    private lateinit var etParentPin: EditText

    private lateinit var btnPermOverlay: Button
    private lateinit var btnPermUsage: Button
    private lateinit var btnPermAccessibility: Button
    private lateinit var btnPermAdmin: Button
    private lateinit var btnPermBattery: Button

    private var pinAuthenticatedThisVisit = false
    private var setupServer: LocalSetupServer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = GuardPrefs(this)
        usageMonitor = UsageMonitor(this, prefs)

        bindViews()
        loadConfigIntoFields()
        setupListeners()
        requestNotificationPermissionIfNeeded()

        // Require parent PIN if already configured and parent session is not active
        if (prefs.botToken.isNotBlank() && !prefs.isParentSessionActive()) {
            showPinGateDialog()
        } else {
            pinAuthenticatedThisVisit = true
            prefs.parentSessionUnlockedUntilMs = System.currentTimeMillis() + 10 * 60_000L
        }

        if (prefs.serviceEnabled && !GuardForegroundService.isRunning) {
            GuardForegroundService.start(this, fromBoot = false)
        }
    }

    override fun onResume() {
        super.onResume()
        if (pinAuthenticatedThisVisit) {
            // Refresh 10-minute parent session while actively configuring permissions
            prefs.parentSessionUnlockedUntilMs = System.currentTimeMillis() + 10 * 60_000L
            startLocalQrSetupServer()
        }
        refreshStatusUI()
    }

    override fun onPause() {
        super.onPause()
        stopLocalQrSetupServer()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopLocalQrSetupServer()
        uiScope.cancel()
    }

    private fun startLocalQrSetupServer() {
        if (setupServer != null) return
        val server = LocalSetupServer(prefs) { summary ->
            runOnUiThread {
                loadConfigIntoFields()
                GuardForegroundService.stop(this)
                GuardForegroundService.start(this, fromBoot = false)
                tvActionResult.setTextColor(ContextCompat.getColor(this, R.color.accent_green))
                tvActionResult.text = "✅ $summary — Đã tự động khởi chạy dịch vụ!"
                refreshStatusUI()
                Toast.makeText(this, "✅ Đã nhận cấu hình từ điện thoại!", Toast.LENGTH_LONG).show()
            }
        }
        val url = server.start()
        if (url != null) {
            setupServer = server
            tvQrUrl.text = url
            val bmp = QrCodeHelper.generate(url, sizePx = 360)
            if (bmp != null) {
                ivQrSetup.setImageBitmap(bmp)
            }
        } else {
            tvQrUrl.text = "Chưa có kết nối Wi-Fi/LAN để tạo mã QR."
        }
    }

    private fun stopLocalQrSetupServer() {
        setupServer?.stop()
        setupServer = null
    }

    private fun bindViews() {
        tvServiceBadge = findViewById(R.id.tvServiceBadge)
        tvLiveStatus = findViewById(R.id.tvLiveStatus)
        tvActionResult = findViewById(R.id.tvActionResult)
        ivQrSetup = findViewById(R.id.ivQrSetup)
        tvQrUrl = findViewById(R.id.tvQrUrl)
        etBoxName = findViewById(R.id.etBoxName)
        etBotToken = findViewById(R.id.etBotToken)
        etAdminIds = findViewById(R.id.etAdminIds)
        etDailyLimit = findViewById(R.id.etDailyLimit)
        etParentPin = findViewById(R.id.etParentPin)

        btnPermOverlay = findViewById(R.id.btnPermOverlay)
        btnPermUsage = findViewById(R.id.btnPermUsage)
        btnPermAccessibility = findViewById(R.id.btnPermAccessibility)
        btnPermAdmin = findViewById(R.id.btnPermAdmin)
        btnPermBattery = findViewById(R.id.btnPermBattery)
    }

    private fun loadConfigIntoFields() {
        etBoxName.setText(prefs.boxName)
        etBotToken.setText(prefs.botToken)
        etAdminIds.setText(prefs.adminChatIdsRaw)
        etDailyLimit.setText(prefs.dailyLimitMinutes.toString())
        etParentPin.setText(prefs.parentPin)
    }

    private fun setupListeners() {
        findViewById<Button>(R.id.btnSaveConfig).setOnClickListener {
            saveConfig()
        }

        findViewById<Button>(R.id.btnTestTelegram).setOnClickListener {
            testTelegramConnection()
        }

        btnPermOverlay.setOnClickListener {
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } catch (_: Exception) {
                openFallbackSettings()
            }
        }

        btnPermUsage.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            } catch (_: Exception) {
                openFallbackSettings()
            }
        }

        btnPermAccessibility.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (_: Exception) {
                openFallbackSettings()
            }
        }

        btnPermAdmin.setOnClickListener {
            try {
                val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                    putExtra(
                        DevicePolicyManager.EXTRA_DEVICE_ADMIN,
                        GuardDeviceAdminReceiver.getComponentName(this@MainActivity)
                    )
                    putExtra(
                        DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                        getString(R.string.device_admin_description)
                    )
                }
                startActivity(intent)
            } catch (_: Exception) {
                openFallbackSettings()
            }
        }

        btnPermBattery.setOnClickListener {
            try {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            } catch (_: Exception) {
                try {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                } catch (_: Exception) {
                    openFallbackSettings()
                }
            }
        }

        findViewById<Button>(R.id.btnTestLock).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Vui lòng cấp quyền 1 (Hiển thị trên ứng dụng khác) trước!", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            prefs.overrideUntilMs = 0L
            prefs.manualLock = true
            prefs.customLockMessage = "Màn hình thử nghiệm khoá TVGuard. Nhập mã PIN (${prefs.parentPin}) hoặc gửi /unlock trên Telegram để mở."
            GuardForegroundService.start(this, fromBoot = false)
            GuardForegroundService.requestReevaluate(this)
        }

        findViewById<Button>(R.id.btnRefreshStatus).setOnClickListener {
            loadConfigIntoFields()
            refreshStatusUI()
            Toast.makeText(this, "Đã làm mới trạng thái", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnReleaseAdmin).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("🔓 Gỡ quyền Device Owner / Admin")
                .setMessage("Thao tác này sẽ tắt bảo vệ chống gỡ và gỡ quyền Device Owner / Device Admin để bạn có thể gỡ cài đặt TVGuard bình thường mà không cần Reset Box. Tiếp tục?")
                .setPositiveButton("Đồng ý gỡ quyền") { _, _ ->
                    prefs.protectionEnabled = false
                    prefs.manualLock = false
                    GuardForegroundService.requestReevaluate(this)
                    val msg = GuardDeviceAdminReceiver.releaseDeviceOwnerAndAdmin(this)
                    tvActionResult.setTextColor(ContextCompat.getColor(this, R.color.accent_amber))
                    tvActionResult.text = msg
                    refreshStatusUI()
                    Toast.makeText(this, "Đã gỡ quyền bảo vệ! Có thể gỡ TVGuard bình thường.", Toast.LENGTH_LONG).show()
                }
                .setNegativeButton("Huỷ", null)
                .show()
        }
    }

    private fun saveConfig() {
        val boxName = etBoxName.text.toString().trim().ifEmpty { "Android TV Box" }
        val token = etBotToken.text.toString().trim()
        val adminIds = etAdminIds.text.toString().trim()
        val dailyLimit = etDailyLimit.text.toString().trim().toIntOrNull() ?: 120
        val pin = etParentPin.text.toString().trim()

        if (!pin.matches(Regex("^\\d{4,8}$"))) {
            tvActionResult.setTextColor(ContextCompat.getColor(this, R.color.accent_red))
            tvActionResult.text = "❌ Mã PIN phải gồm 4 đến 8 chữ số!"
            return
        }

        prefs.boxName = boxName
        prefs.botToken = token
        prefs.adminChatIdsRaw = adminIds
        prefs.dailyLimitMinutes = dailyLimit.coerceAtLeast(0)
        prefs.parentPin = pin
        prefs.serviceEnabled = true

        // Restart service to apply new token cleanly
        GuardForegroundService.stop(this)
        GuardForegroundService.start(this, fromBoot = false)

        tvActionResult.setTextColor(ContextCompat.getColor(this, R.color.accent_green))
        tvActionResult.text = "✅ Đã lưu cấu hình và khởi chạy dịch vụ giám sát!"
        refreshStatusUI()
    }

    private fun testTelegramConnection() {
        val token = etBotToken.text.toString().trim()
        if (token.isBlank()) {
            tvActionResult.setTextColor(ContextCompat.getColor(this, R.color.accent_red))
            tvActionResult.text = "❌ Vui lòng nhập Telegram Bot Token trước!"
            return
        }
        tvActionResult.setTextColor(ContextCompat.getColor(this, R.color.accent_blue))
        tvActionResult.text = "⏳ Đang kiểm tra kết nối Telegram..."

        uiScope.launch {
            val client = TelegramBotClient()
            val (ok, info) = withContext(Dispatchers.IO) { client.getMe(token) }
            if (ok) {
                val ids = etAdminIds.text.toString()
                    .split(",", ";", " ", "\n")
                    .mapNotNull { it.trim().toLongOrNull() }
                var sentCount = 0
                if (ids.isNotEmpty()) {
                    withContext(Dispatchers.IO) {
                        for (id in ids) {
                            if (client.sendMessage(token, id, "✅ Kết nối thành công với <b>${etBoxName.text}</b>!")) {
                                sentCount++
                            }
                        }
                    }
                }
                tvActionResult.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent_green))
                tvActionResult.text = if (ids.isEmpty()) {
                    "✅ Bot hợp lệ ($info)! Hãy mở Telegram gửi /start cho $info để tự động liên kết Chat ID."
                } else {
                    "✅ Bot hợp lệ ($info)! Đã gửi tin nhắn test tới $sentCount/${ids.size} Admin."
                }
            } else {
                tvActionResult.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent_red))
                tvActionResult.text = "❌ Lỗi Telegram: $info"
            }
        }
    }

    private fun refreshStatusUI() {
        val svcRunning = GuardForegroundService.isRunning
        val tgConnected = GuardForegroundService.telegramConnected
        val usedSec = prefs.getUsedSecondsToday()
        val limitSec = prefs.getEffectiveDailyLimitSeconds()
        val sched = ScheduleManager.evaluateNow(prefs.getSchedule())

        tvServiceBadge.text = when {
            svcRunning && tgConnected -> "🟢 Service & Telegram ONLINE"
            svcRunning -> "🟡 Service chạy (Telegram chờ kết nối)"
            else -> "🔴 Service đang tắt"
        }
        tvServiceBadge.setTextColor(
            ContextCompat.getColor(
                this,
                when {
                    svcRunning && tgConnected -> R.color.accent_green
                    svcRunning -> R.color.accent_amber
                    else -> R.color.accent_red
                }
            )
        )

        val limitStr = if (limitSec <= 0L) "Không giới hạn" else "${limitSec / 60} phút"
        val adminsStr = prefs.getAdminChatIds().joinToString(", ").ifEmpty { "Chưa liên kết (gửi /start cho bot)" }
        val tgErr = if (!tgConnected && GuardForegroundService.lastTelegramError.isNotBlank()) {
            "\n• Ghi chú Telegram: ${GuardForegroundService.lastTelegramError}"
        } else ""

        tvLiveStatus.text = buildString {
            append("• Thời gian xem hôm nay: ${UsageMonitor.formatDuration(usedSec)} / $limitStr")
            append("   |   Khung giờ: ${sched.activeWindowText ?: "Cả ngày"}")
            append("\n• Admin Telegram: $adminsStr")
            append("   |   Chống gỡ: ${if (prefs.protectionEnabled) "BẬT" else "TẮT"}")
            append(tgErr)
        }

        val overlayOk = Settings.canDrawOverlays(this)
        val usageOk = usageMonitor.hasUsageStatsPermission()
        val accOk = GuardAccessibilityService.isRunning()
        val ownerOk = GuardDeviceAdminReceiver.isDeviceOwner(this)
        val adminOk = GuardDeviceAdminReceiver.isAdminActive(this)
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val batteryOk = pm?.isIgnoringBatteryOptimizations(packageName) == true

        btnPermOverlay.text = "${if (overlayOk) "✅" else "❌"} 1. Hiển thị trên ứng dụng khác (Khoá màn hình)"
        btnPermUsage.text = "${if (usageOk) "✅" else "❌"} 2. Quyền thống kê ứng dụng (Usage Stats)"
        btnPermAccessibility.text = "${if (accOk) "✅" else "❌"} 3. Dịch vụ Trợ năng (Giám sát app & Chặn gỡ)"
        btnPermAdmin.text = when {
            ownerOk -> "✅ 4. Device Owner (Chống gỡ tối đa)"
            adminOk -> "✅ 4. Quản trị viên thiết bị (Device Admin)"
            else -> "❌ 4. Quản trị viên thiết bị (Chống gỡ cài đặt)"
        }
        btnPermBattery.text = "${if (batteryOk) "✅" else "❌"} 5. Bỏ qua tối ưu hoá pin (Chạy nền ổn định)"
    }

    private fun showPinGateDialog() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = "Nhập mã PIN phụ huynh"
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("🔐 Xác thực phụ huynh")
            .setMessage("Nhập mã PIN để mở cài đặt TVGuard:")
            .setView(input)
            .setCancelable(false)
            .setPositiveButton("Mở khoá", null)
            .setNegativeButton("Thoát") { _, _ -> finish() }
            .create()

        dialog.setOnShowListener {
            val positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            positive.setOnClickListener {
                if (input.text.toString().trim() == prefs.parentPin) {
                    pinAuthenticatedThisVisit = true
                    prefs.parentSessionUnlockedUntilMs = System.currentTimeMillis() + 10 * 60_000L
                    startLocalQrSetupServer()
                    dialog.dismiss()
                } else {
                    input.error = "Sai mã PIN!"
                    input.setText("")
                }
            }
        }
        dialog.show()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    100
                )
            }
        }
    }

    private fun openFallbackSettings() {
        try {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        } catch (_: Exception) {
            Toast.makeText(this, "Vui lòng mở Cài đặt của Android Box để cấp quyền thủ công.", Toast.LENGTH_LONG).show()
        }
    }
}
