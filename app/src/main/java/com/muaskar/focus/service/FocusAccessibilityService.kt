package com.muaskar.focus.service

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.os.UserManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.content.ContextCompat
import com.muaskar.focus.MainActivity
import com.muaskar.focus.model.ActiveSessionState
import com.muaskar.focus.model.FocusScoring
import com.muaskar.focus.model.PackageGuardHelper
import com.muaskar.focus.storage.FocusPrefs

/**
 * Super-strong (<20ms) window, Recents, floating-popup & split-screen interceptor via AccessibilityService.
 * Shares PackageGuardHelper with FocusLockService so installed educational platforms (WebAPK / PWA / TWA)
 * and their linked host browser run smoothly without false kick-outs while blocking every distractor.
 */
class FocusAccessibilityService : AccessibilityService() {

    private lateinit var prefs: FocusPrefs
    private var cachedState: ActiveSessionState? = null
    private var cachedEffectiveAllowed: Set<String> = emptySet()
    private var cachedVersion: Long = -1L
    private var lastCacheCheckMs: Long = 0L
    private var lastRedirectMs = 0L
    private var lastServiceReviveMs = 0L

    override fun onCreate() {
        super.onCreate()
        prefs = FocusPrefs(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val state = getCachedActiveState() ?: return
        val now = System.currentTimeMillis()
        if (prefs.computeSafeRemainingMs(state, now) <= 1000L) return

        // Always keep watchdog foreground service alive even if OEM killed it
        if (!FocusLockService.isRunning && now - lastServiceReviveMs > 2500L) {
            lastServiceReviveMs = now
            reviveLockService(launchAllowed = false)
        }

        // Wait until user unlocks phone after Direct Boot before redirecting activities
        if (!isUserUnlocked()) return

        val blockedPkg = when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val pkg = event.packageName?.toString().orEmpty()
                val cls = event.className?.toString().orEmpty()
                val isBlockedSystemOverlay = PackageGuardHelper.isBlockedOverlayClass(cls)

                if (isBlockedSystemOverlay) {
                    pkg.ifBlank { "system_overlay" }
                } else if (pkg.isNotBlank() && !PackageGuardHelper.isPackageAllowedNow(this, pkg, cachedEffectiveAllowed)) {
                    pkg
                } else {
                    null
                }
            }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> findBlockedInteractiveWindow()
            else -> null
        } ?: return

        val isTamper = FocusScoring.TAMPER_PACKAGES.contains(blockedPkg)

        // Instant zero-delay back action (avoid unnecessary BACK on raw home screen bounce)
        if (!isHomeLauncher(blockedPkg)) {
            try {
                performGlobalAction(GLOBAL_ACTION_BACK)
            } catch (_: Exception) {
            }
        }

        // Instant full-screen shield overlay call (zero Intent latency!)
        FocusLockService.showShieldInstant(isTamper)

        if (now - lastRedirectMs < 350L) return
        lastRedirectMs = now

        if (FocusLockService.isRunning) {
            val trigger = Intent(this, FocusLockService::class.java).apply {
                action = FocusLockService.ACTION_INTERCEPT_BLOCKED
                putExtra(FocusLockService.EXTRA_BLOCKED_PKG, blockedPkg)
                putExtra(FocusLockService.EXTRA_IS_TAMPER, isTamper)
            }
            try {
                startService(trigger)
            } catch (_: Exception) {
            }
        } else {
            reviveLockService(launchAllowed = true)
        }

        launchBestAllowedTarget(state)
    }

    override fun onInterrupt() {}

    private fun getCachedActiveState(): ActiveSessionState? {
        val now = System.currentTimeMillis()
        val v = FocusPrefs.stateVersion
        if (v != cachedVersion || now - lastCacheCheckMs > 1500L) {
            val st = prefs.getActiveSession()
            cachedState = st
            cachedEffectiveAllowed = if (st != null) {
                PackageGuardHelper.expandAllowedPackages(this, st.allowedPackages, st.linkedPackages).effectivePackages
            } else {
                emptySet()
            }
            cachedVersion = v
            lastCacheCheckMs = now
        }
        return cachedState
    }

    private fun reviveLockService(launchAllowed: Boolean) {
        val revive = Intent(this, FocusLockService::class.java).apply {
            action = FocusLockService.ACTION_RESUME
            putExtra(FocusLockService.EXTRA_LAUNCH_ALLOWED_NOW, launchAllowed)
        }
        try {
            ContextCompat.startForegroundService(this, revive)
        } catch (_: Exception) {
        }
    }

    private fun launchBestAllowedTarget(state: ActiveSessionState) {
        val preferred = state.allowedPackages.getOrNull(state.lastAllowedIndex) ?: state.allowedPackages.firstOrNull().orEmpty()
        if (PackageGuardHelper.launchPackageSmart(this, preferred, state.allowedPackages)) {
            return
        }
        // Safe fallback if every allowed app was uninstalled mid-session
        val home = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        try {
            startActivity(home)
        } catch (_: Exception) {
        }
    }

    /** Scans all active application windows to defeat split-screen and floating pop-up bypasses. */
    private fun findBlockedInteractiveWindow(): String? {
        return try {
            val wins = windows ?: return null
            for (w in wins) {
                if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                val pkg = w.root?.packageName?.toString() ?: continue
                if (pkg.isNotBlank() && !PackageGuardHelper.isPackageAllowedNow(this, pkg, cachedEffectiveAllowed)) {
                    return pkg
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun isHomeLauncher(pkg: String): Boolean {
        return try {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val info = packageManager.resolveActivity(homeIntent, 0)
            info?.activityInfo?.packageName == pkg
        } catch (_: Exception) {
            false
        }
    }

    private fun isUserUnlocked(): Boolean {
        return try {
            val um = getSystemService(Context.USER_SERVICE) as? UserManager
            um?.isUserUnlocked ?: true
        } catch (_: Exception) {
            true
        }
    }
}
