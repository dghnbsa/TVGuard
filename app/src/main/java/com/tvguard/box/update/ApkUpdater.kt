package com.tvguard.box.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.tvguard.box.admin.GuardDeviceAdminReceiver
import com.tvguard.box.data.GuardPrefs
import java.io.File
import java.io.FileInputStream

data class ApkInstallStartResult(
    val ok: Boolean,
    val message: String,
    val silentExpected: Boolean = false
)

object ApkUpdater {

    fun getTempApkFile(context: Context): File {
        val dir = File(context.cacheDir, "ota").apply { mkdirs() }
        return File(dir, "tvguard_update.apk")
    }

    fun installApk(context: Context, prefs: GuardPrefs, apkFile: File): ApkInstallStartResult {
        if (!apkFile.exists() || apkFile.length() < 100_000L) {
            return ApkInstallStartResult(false, "File APK không hợp lệ hoặc tải xuống chưa hoàn tất.")
        }

        val pm = context.packageManager
        val archiveInfo = try {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkFile.absolutePath, 0)
        } catch (_: Exception) {
            null
        } ?: return ApkInstallStartResult(false, "Không đọc được thông tin file APK (file bị lỗi hoặc không phải APK).")

        if (archiveInfo.packageName != context.packageName) {
            apkFile.delete()
            return ApkInstallStartResult(
                false,
                "Sai package: file này là `${archiveInfo.packageName}`, không phải TVGuard (`${context.packageName}`)."
            )
        }

        val targetVersionName = archiveInfo.versionName ?: "?"
        val isDeviceOwner = GuardDeviceAdminReceiver.isDeviceOwner(context)

        // If not Device Owner on Android 8+, check REQUEST_INSTALL_PACKAGES permission
        if (!isDeviceOwner && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !pm.canRequestPackageInstalls()) {
            // Temporarily unlock parent session so Settings isn't blocked if opened on TV
            prefs.parentSessionUnlockedUntilMs = System.currentTimeMillis() + 2 * 60_000L
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            } catch (_: Exception) {
            }
            return ApkInstallStartResult(
                false,
                "TVGuard chưa có quyền cài đặt ứng dụng không rõ nguồn gốc.\n" +
                    "• Cách 1: Bấm bật cho phép trên màn hình TV vừa mở.\n" +
                    "• Cách 2 (ADB): <code>adb shell appops set com.tvguard.box REQUEST_INSTALL_PACKAGES allow</code>\n" +
                    "Sau đó gửi lại file APK này."
            )
        }

        // Allow PackageInstaller UI for 2 minutes in case 1-tap confirmation is shown
        prefs.parentSessionUnlockedUntilMs = System.currentTimeMillis() + 2 * 60_000L

        return try {
            val packageInstaller = pm.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(context.packageName)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
            }

            val sessionId = packageInstaller.createSession(params)
            val session = packageInstaller.openSession(sessionId)
            session.use { s ->
                s.openWrite("tvguard_update", 0, apkFile.length()).use { out ->
                    FileInputStream(apkFile).use { input ->
                        input.copyTo(out)
                    }
                    s.fsync(out)
                }

                val intent = Intent(context, UpdateResultReceiver::class.java).apply {
                    action = UpdateResultReceiver.ACTION_INSTALL_RESULT
                    putExtra(UpdateResultReceiver.EXTRA_VERSION_NAME, targetVersionName)
                }
                val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                } else {
                    PendingIntent.FLAG_UPDATE_CURRENT
                }
                val pendingIntent = PendingIntent.getBroadcast(context, sessionId, intent, flags)
                s.commit(pendingIntent.intentSender)
            }

            // Clean up temp APK after streaming into PackageInstaller session
            apkFile.delete()

            val modeNote = if (isDeviceOwner) {
                "Đang <b>cài ngầm tự động</b> (Device Owner) — không cần bấm gì trên TV."
            } else {
                "Nếu hệ thống yêu cầu xác nhận, hãy bấm <b>Cập nhật / Cài đặt (1 chạm)</b> trên màn hình TV."
            }
            ApkInstallStartResult(
                ok = true,
                message = "Đang tiến hành cập nhật lên <b>v$targetVersionName</b>...\n$modeNote",
                silentExpected = isDeviceOwner
            )
        } catch (e: Exception) {
            apkFile.delete()
            ApkInstallStartResult(false, "Lỗi khi bắt đầu cài đặt: ${e.message}")
        }
    }
}
