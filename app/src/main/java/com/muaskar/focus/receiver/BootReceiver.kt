package com.muaskar.focus.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.muaskar.focus.service.FocusLockService
import com.muaskar.focus.storage.FocusPrefs

/**
 * Automatically resumes and re-anchors an active strict focus session after:
 * - Full device reboot (LOCKED_BOOT_COMPLETED / BOOT_COMPLETED / QUICKBOOT_POWERON)
 * - Screen unlock (USER_PRESENT / USER_UNLOCKED)
 * - System clock / date / timezone change
 * - App update (MY_PACKAGE_REPLACED)
 * - Periodic AlarmManager watchdog pulse if the OEM killed the service
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val prefs = FocusPrefs(context)
        val saved = prefs.getActiveSession() ?: return
        val remaining = prefs.computeSafeRemainingMs(saved)
        if (remaining <= 1000L) {
            // Let FocusLockService gracefully record & finalize the finished session if needed
            if (!FocusLockService.isRunning) {
                val finalizeIntent = Intent(context, FocusLockService::class.java).apply {
                    action = FocusLockService.ACTION_RESUME
                }
                try {
                    ContextCompat.startForegroundService(context, finalizeIntent)
                } catch (_: Exception) {
                }
            }
            return
        }

        val action = intent?.action.orEmpty()
        val isBootLike = action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == Intent.ACTION_BOOT_COMPLETED ||
            action == "android.intent.action.QUICKBOOT_POWERON" ||
            action == "com.htc.intent.action.QUICKBOOT_POWERON"

        if (isBootLike) {
            prefs.reanchorAfterBoot()
        }

        val shouldLaunchApp = isBootLike ||
            action == Intent.ACTION_USER_PRESENT ||
            action == Intent.ACTION_USER_UNLOCKED ||
            action == FocusLockService.ACTION_WATCHDOG_REVIVE

        val resumeIntent = Intent(context, FocusLockService::class.java).apply {
            this.action = FocusLockService.ACTION_RESUME
            putExtra(FocusLockService.EXTRA_LAUNCH_ALLOWED_NOW, shouldLaunchApp)
        }
        try {
            ContextCompat.startForegroundService(context, resumeIntent)
        } catch (_: Exception) {
        }
    }
}
