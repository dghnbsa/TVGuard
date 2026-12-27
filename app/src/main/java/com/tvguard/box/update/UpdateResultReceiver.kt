package com.tvguard.box.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import com.tvguard.box.data.GuardPrefs
import com.tvguard.box.service.GuardForegroundService

class UpdateResultReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_INSTALL_RESULT = "com.tvguard.box.ACTION_INSTALL_RESULT"
        const val EXTRA_VERSION_NAME = "extra_version_name"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""
        val ver = intent.getStringExtra(EXTRA_VERSION_NAME) ?: ""

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // Silent install not allowed (not Device Owner) -> launch 1-tap confirmation UI on TV
                val prefs = GuardPrefs(context)
                prefs.parentSessionUnlockedUntilMs = System.currentTimeMillis() + 2 * 60_000L
                val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmIntent != null) {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        context.startActivity(confirmIntent)
                        GuardForegroundService.notifyTamperAttempt(
                            context,
                            "📲 Đã bật hộp thoại cập nhật <b>v$ver</b> trên màn hình TV — hãy bấm <b>Cập nhật (1 chạm)</b> bằng remote."
                        )
                    } catch (e: Exception) {
                        GuardForegroundService.notifyTamperAttempt(
                            context,
                            "❌ Không thể mở hộp thoại cài đặt trên TV: ${e.message}"
                        )
                    }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                GuardForegroundService.notifyTamperAttempt(
                    context,
                    "✅ Đã cập nhật TVGuard thành công lên bản <b>v$ver</b>!"
                )
            }
            else -> {
                GuardForegroundService.notifyTamperAttempt(
                    context,
                    "❌ Cập nhật thất bại (mã $status): $message"
                )
            }
        }
    }
}
