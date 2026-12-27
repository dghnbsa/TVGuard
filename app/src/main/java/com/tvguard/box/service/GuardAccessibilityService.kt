package com.tvguard.box.service

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import com.tvguard.box.data.GuardPrefs

class GuardAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: GuardAccessibilityService? = null
            private set

        @Volatile
        var currentPackageName: String? = null
            private set

        @Volatile
        var isLockedState: Boolean = false

        private val PROTECTED_PACKAGES = setOf(
            "com.android.settings",
            "com.android.tv.settings",
            "com.google.android.packageinstaller",
            "com.android.packageinstaller",
            "com.miui.securitycenter"
        )

        fun isRunning(): Boolean = instance != null

        fun requestGoHome(): Boolean {
            return instance?.performGlobalAction(GLOBAL_ACTION_HOME) ?: false
        }

        fun requestLockScreen(): Boolean {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return instance?.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) ?: false
            }
            return false
        }
    }

    private lateinit var prefs: GuardPrefs
    private var lastTamperNotifyMs: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        prefs = GuardPrefs(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg.isBlank() || pkg == "com.android.systemui") return

        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            currentPackageName = pkg

            // If TV is currently locked and user tried to launch another app via remote hotkey (YouTube/Netflix/Home)
            if (isLockedState && pkg != packageName) {
                performGlobalAction(GLOBAL_ACTION_HOME)
                GuardForegroundService.requestReassertLock(this)
                return
            }

            // Per-app blocking (e.g., YouTube, TikTok, Netflix, games)
            if (pkg != packageName && pkg in prefs.getBlockedPackages()) {
                performGlobalAction(GLOBAL_ACTION_HOME)
                GuardForegroundService.notifyBlockedAppAttempt(this, pkg)
                return
            }

            // Anti-tamper: block Settings & Package Installer unless parent unlocked session with PIN
            if (prefs.protectionEnabled && !prefs.isParentSessionActive() && pkg in PROTECTED_PACKAGES) {
                performGlobalAction(GLOBAL_ACTION_HOME)
                val now = System.currentTimeMillis()
                if (now - lastTamperNotifyMs > 30_000L) {
                    lastTamperNotifyMs = now
                    GuardForegroundService.notifyTamperAttempt(
                        this,
                        "🛡️ Đã chặn truy cập trái phép vào `$pkg` (Chống gỡ/sửa cài đặt đang bật)."
                    )
                }
            }
        }
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) {
            instance = null
        }
    }
}
