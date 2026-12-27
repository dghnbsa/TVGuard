package com.tvguard.box.admin

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.tvguard.box.service.GuardForegroundService

class GuardDeviceAdminReceiver : DeviceAdminReceiver() {

    override fun onDisableRequested(context: Context, intent: Intent): CharSequence {
        GuardForegroundService.notifyTamperAttempt(
            context,
            "⚠️ Cảnh báo: Có người đang cố tắt quyền Quản trị thiết bị (Device Admin) để gỡ TVGuard!"
        )
        return "TVGuard đang bảo vệ Android Box. Phụ huynh sẽ nhận được thông báo nếu bạn tắt quyền này."
    }

    override fun onDisabled(context: Context, intent: Intent) {
        super.onDisabled(context, intent)
        GuardForegroundService.notifyTamperAttempt(
            context,
            "🚨 Cảnh báo nghiêm trọng: Quyền Quản trị thiết bị của TVGuard vừa bị tắt!"
        )
    }

    companion object {
        fun getComponentName(context: Context): ComponentName {
            return ComponentName(context.applicationContext, GuardDeviceAdminReceiver::class.java)
        }

        fun isAdminActive(context: Context): Boolean {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                ?: return false
            return dpm.isAdminActive(getComponentName(context))
        }

        fun isDeviceOwner(context: Context): Boolean {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                ?: return false
            return dpm.isDeviceOwnerApp(context.packageName)
        }

        fun enforceDeviceOwnerProtections(context: Context) {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                ?: return
            if (!dpm.isDeviceOwnerApp(context.packageName)) return
            try {
                dpm.setUninstallBlocked(getComponentName(context), context.packageName, true)
            } catch (_: Exception) {
            }
        }

        fun lockDeviceNow(context: Context): Boolean {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                ?: return false
            if (!dpm.isAdminActive(getComponentName(context))) return false
            return try {
                dpm.lockNow()
                true
            } catch (_: Exception) {
                false
            }
        }

        /**
         * Cleanly removes Device Owner and Device Admin so the app can be uninstalled normally
         * without needing a factory reset.
         */
        fun releaseDeviceOwnerAndAdmin(context: Context): String {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                ?: return "Không tìm thấy DevicePolicyManager."
            val admin = getComponentName(context)
            val steps = mutableListOf<String>()
            try {
                if (dpm.isDeviceOwnerApp(context.packageName)) {
                    dpm.setUninstallBlocked(admin, context.packageName, false)
                    @Suppress("DEPRECATION")
                    dpm.clearDeviceOwnerApp(context.packageName)
                    steps.add("Đã gỡ quyền Device Owner & mở khoá gỡ cài đặt")
                }
            } catch (e: Exception) {
                steps.add("Lỗi gỡ Device Owner: ${e.message}")
            }
            try {
                if (dpm.isAdminActive(admin)) {
                    dpm.removeActiveAdmin(admin)
                    steps.add("Đã tắt quyền Device Admin")
                }
            } catch (e: Exception) {
                steps.add("Lỗi tắt Device Admin: ${e.message}")
            }
            return if (steps.isEmpty()) {
                "Ứng dụng chưa bật Device Admin hay Device Owner — bạn có thể gỡ cài đặt bình thường."
            } else {
                steps.joinToString("\n") + "\nBây giờ bạn có thể gỡ cài đặt TVGuard bình thường trong Cài đặt hoặc qua ADB."
            }
        }
    }
}
