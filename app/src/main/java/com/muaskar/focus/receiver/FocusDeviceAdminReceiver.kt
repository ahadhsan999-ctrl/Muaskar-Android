package com.muaskar.focus.receiver

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import com.muaskar.focus.storage.FocusPrefs

/**
 * Prevents the user from uninstalling Muaskar Focus while Device Admin protection is active.
 */
class FocusDeviceAdminReceiver : DeviceAdminReceiver() {
    override fun onDisableRequested(context: Context, intent: Intent): CharSequence? {
        val prefs = FocusPrefs(context)
        return if (prefs.hasUnexpiredActiveSession()) {
            "🔒 لا يمكن إيقاف الحماية أو حذف التطبيق أثناء جلسة التركيز النشطة!"
        } else {
            "سيتم إيقاف حماية منع الحذف لتطبيق معسكر التركيز."
        }
    }
}
