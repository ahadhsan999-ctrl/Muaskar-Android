package com.muaskar.focus.service

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.UserManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.muaskar.focus.MainActivity
import com.muaskar.focus.R
import com.muaskar.focus.model.ActiveSessionState
import com.muaskar.focus.model.FocusScoring
import com.muaskar.focus.model.PackageGuardHelper
import com.muaskar.focus.model.SessionRecord
import com.muaskar.focus.receiver.BootReceiver
import com.muaskar.focus.storage.FocusPrefs
import java.time.LocalDate
import kotlin.math.abs

/**
 * Ironclad Dual-Engine Focus Lock Service (Direct Boot Aware):
 * - ALWAYS calls ServiceCompat.startForeground() immediately on start (prevents Android 12-15 FGS crash).
 * - Persists ActiveSessionState + BOOT_COUNT in Device-Protected Storage with commit() to survive reboot & hard power-off.
 * - Schedules a repeating watchdog AlarmManager pulse (45s) while active and cancels it cleanly on finish.
 * - Listens dynamically to USER_UNLOCKED, SCREEN_ON, TIME_SET & TIMEZONE_CHANGED to snap back instantly.
 * - Refuses overwriting an active strict session via duplicate ACTION_START intents.
 * - Shows an edge-to-edge Lock Shield (cutout-aware) over ANY blocked or anti-tamper app.
 * - Hosts the sleek Samsung Edge-style flush hidden switcher handle (0%-80% opacity).
 */
class FocusLockService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: FocusPrefs
    private lateinit var windowManager: WindowManager
    private lateinit var usageStatsManager: UsageStatsManager

    private var allowedPackages: List<String> = emptyList()
    private var linkedPackages: List<String> = emptyList()
    private var effectiveAllowedPackages: Set<String> = emptySet()
    private var currentAllowedIndex: Int = 0
    private var sessionSubject: String = ""
    private var totalSeconds: Int = 0
    private var startWallMs: Long = 0L
    private var endWallMs: Long = 0L
    private var strictMode: Boolean = true
    private var driftCount: Int = 0
    private var lastRedirectMs: Long = 0L
    private var lastKnownFgPkg: String? = null
    private var sessionFinalized: Boolean = false
    private var isPreviewMode: Boolean = false
    private var heartbeatCounter: Int = 0
    private var receiverRegistered: Boolean = false

    private var stealthView: View? = null
    private var stealthParams: WindowManager.LayoutParams? = null
    private var edgeSnapAnimator: ValueAnimator? = null
    private var pickerView: View? = null
    private var miniTimerView: View? = null
    private var shieldView: View? = null
    private var lastTapMs: Long = 0L
    private var pendingSingleTap: Runnable? = null
    private var pendingLongPress: Runnable? = null

    private val systemEventReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!isRunning || sessionFinalized) return
            when (intent?.action) {
                Intent.ACTION_USER_UNLOCKED,
                Intent.ACTION_USER_PRESENT -> {
                    // Phone just unlocked after reboot — attach edge handle & bring back allowed study app!
                    if (prefs.stealthEnabled && Settings.canDrawOverlays(this@FocusLockService)) {
                        showStealthOverlay()
                    }
                    val target = allowedPackages.getOrNull(currentAllowedIndex) ?: allowedPackages.firstOrNull()
                    if (!target.isNullOrBlank()) launchPackageOrHome(target)
                }
                Intent.ACTION_SCREEN_ON -> {
                    if (isUserUnlocked()) {
                        checkForegroundApp(System.currentTimeMillis())
                    }
                }
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED -> {
                    // Re-anchor immediately using monotonic elapsedRealtime so clock tampering achieves nothing!
                    prefs.updateActiveSessionHeartbeat(
                        remainingSeconds * 1000L,
                        driftCount,
                        currentAllowedIndex,
                        System.currentTimeMillis()
                    )
                }
            }
        }
    }

    private val dimRunnable = Runnable {
        stealthView?.animate()?.alpha(prefs.stealthOpacityPercent / 100f)?.setDuration(320)?.start()
    }
    private val autoClosePickerRunnable = Runnable { removePickerOverlay() }
    private val autoHideMiniTimerRunnable = Runnable { removeMiniTimerOverlay() }
    private val autoHideShieldRunnable = Runnable { removeShieldOverlay() }
    private val endPreviewRunnable = Runnable {
        if (isPreviewMode && !isRunning) {
            isPreviewMode = false
            isPreviewing = false
            removeStealthOverlay()
            stopSelf()
        }
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!isRunning) return
            val nowMs = System.currentTimeMillis()
            val state = prefs.getActiveSession()
            if (state == null) {
                finishSession(completed = true)
                return
            }
            val remMs = prefs.computeSafeRemainingMs(state, nowMs)
            val remSec = (remMs / 1000L).toInt().coerceAtLeast(0)

            remainingSeconds = remSec
            currentDrifts = driftCount
            activeTotalSeconds = totalSeconds
            activeStrictMode = strictMode

            if (remSec <= 0) {
                finishSession(completed = true)
                return
            }

            heartbeatCounter++
            if (heartbeatCounter % 5 == 0) {
                prefs.updateActiveSessionHeartbeat(remMs, driftCount, currentAllowedIndex, nowMs)
                updateNotification(remSec)
            }
            // Refresh repeating watchdog alarm roughly every 30s
            if (heartbeatCounter % 150 == 0) {
                scheduleWatchdogRevive(WATCHDOG_INTERVAL_MS)
            }

            val clockText = FocusScoring.formatClock(remSec)
            pickerView?.findViewById<TextView>(R.id.tvOverlayTimer)?.text = clockText
            miniTimerView?.findViewById<TextView>(R.id.tvMiniClock)?.text = clockText
            val pct = if (totalSeconds > 0) (((totalSeconds - remSec).toFloat() / totalSeconds.toFloat()) * 100f).toInt().coerceIn(0, 100) else 0
            miniTimerView?.findViewById<ProgressBar>(R.id.pbMiniProgress)?.progress = pct
            shieldView?.findViewById<TextView>(R.id.tvShieldTimer)?.text = clockText
            shieldView?.findViewById<TextView>(R.id.tvShieldDrifts)?.text = "محاولات الخروج: $driftCount"

            if (isUserUnlocked()) {
                val detached = stealthView?.let { !it.isAttachedToWindow } ?: true
                if (prefs.stealthEnabled && detached && Settings.canDrawOverlays(this@FocusLockService)) {
                    showStealthOverlay()
                }
                checkForegroundApp(nowMs)
            }
            handler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = FocusPrefs(this)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        usageStatsManager = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        createNotificationChannel()
        registerSystemReceiver()
    }

    private fun registerSystemReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_USER_UNLOCKED)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(systemEventReceiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(systemEventReceiver, filter)
            }
            receiverRegistered = true
        } catch (_: Exception) {
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action

        // Recover directly from persisted ActiveSessionState after reboot, crash, or watchdog alarm
        if (action == null || action == ACTION_RESUME) {
            val saved = prefs.getActiveSession()
            val remMs = saved?.let { prefs.computeSafeRemainingMs(it) } ?: 0L
            // Always satisfy startForeground() immediately to prevent Android 12-15 FGS crash
            startForegroundCompat(buildNotification((remMs / 1000L).toInt().coerceAtLeast(0)))

            if (saved != null && remMs > 1000L) {
                val anchored = prefs.reanchorAfterBoot() ?: saved
                val shouldLaunch = intent?.getBooleanExtra(EXTRA_LAUNCH_ALLOWED_NOW, false) ?: false
                activateFromState(anchored, launchFirstApp = shouldLaunch)
                return START_STICKY
            } else if (saved != null && remMs <= 1000L) {
                // Timer expired while phone was powered off — record & congratulate user cleanly!
                allowedPackages = saved.allowedPackages
                sessionSubject = saved.subject
                totalSeconds = saved.totalSeconds
                driftCount = saved.driftCount
                strictMode = saved.strictMode
                remainingSeconds = 0
                finishSession(completed = true)
                return START_NOT_STICKY
            } else {
                cancelWatchdogRevive()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }

        when (action) {
            ACTION_STOP -> {
                val state = prefs.getActiveSession()
                val remMs = if (state != null) prefs.computeSafeRemainingMs(state) else 0L
                if (strictMode && remMs > 1500L) {
                    Toast.makeText(
                        this,
                        "القفل الصارم مفعل! لا يمكن الخروج قبل ${FocusScoring.formatClock((remMs / 1000L).toInt())}",
                        Toast.LENGTH_SHORT
                    ).show()
                    return START_STICKY
                }
                finishSession(completed = (remMs <= 1500L))
                return START_NOT_STICKY
            }
            ACTION_INTERCEPT_BLOCKED -> {
                if (isRunning) {
                    val isTamper = intent.getBooleanExtra(EXTRA_IS_TAMPER, false)
                    val blockedPkg = intent.getStringExtra(EXTRA_BLOCKED_PKG).orEmpty()
                    handleBlockedAttempt(blockedPkg, isTamper, System.currentTimeMillis())
                }
                return if (isRunning) START_STICKY else START_NOT_STICKY
            }
            ACTION_UPDATE_STEALTH -> {
                if (isRunning || isPreviewMode) {
                    if (prefs.stealthEnabled && Settings.canDrawOverlays(this)) {
                        showStealthOverlay()
                    } else {
                        removeStealthOverlay()
                        removePickerOverlay()
                    }
                }
                return if (isRunning) START_STICKY else START_NOT_STICKY
            }
            ACTION_PREVIEW_STEALTH -> {
                if (!isRunning && Settings.canDrawOverlays(this)) {
                    isPreviewMode = true
                    isPreviewing = true
                    showStealthOverlay()
                    stealthView?.alpha = 0.85f
                    scheduleDim()
                    Toast.makeText(
                        this,
                        "معاينة الزر المخفي: اسحبه للمكان المفضل (سيختفي بعد 6 ثوانٍ)",
                        Toast.LENGTH_SHORT
                    ).show()
                    handler.removeCallbacks(endPreviewRunnable)
                    handler.postDelayed(endPreviewRunnable, 6000L)
                }
                return if (isRunning) START_STICKY else START_NOT_STICKY
            }
            ACTION_START -> {
                // Always satisfy startForeground() immediately
                val durMin = intent.getIntExtra(EXTRA_DURATION_MIN, 45).coerceIn(1, 720)
                startForegroundCompat(buildNotification(durMin * 60))

                // Anti-overwrite guard: refuse replacing an unexpired strict session!
                val existing = prefs.getActiveSession()
                if (existing != null && existing.strictMode && prefs.computeSafeRemainingMs(existing) > 1500L) {
                    activateFromState(existing, launchFirstApp = true)
                    return START_STICKY
                }

                handler.removeCallbacks(endPreviewRunnable)
                isPreviewMode = false
                isPreviewing = false
                val pkgs = intent.getStringArrayListExtra(EXTRA_ALLOWED_PACKAGES)?.distinct() ?: emptyList()
                if (pkgs.isEmpty()) {
                    cancelWatchdogRevive()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }
                val expanded = PackageGuardHelper.expandAllowedPackages(this, pkgs)
                val subject = intent.getStringExtra(EXTRA_SUBJECT).orEmpty()
                val strict = intent.getBooleanExtra(EXTRA_STRICT_MODE, true)
                val now = System.currentTimeMillis()
                val totalSec = durMin * 60
                val newState = ActiveSessionState(
                    active = true,
                    subject = subject,
                    allowedPackages = expanded.userPackages,
                    linkedPackages = expanded.linkedBrowserPackages,
                    totalSeconds = totalSec,
                    startWallMs = now,
                    endWallMs = now + (totalSec * 1000L),
                    remainingMsSnapshot = totalSec * 1000L,
                    lastHeartbeatWallMs = now,
                    lastElapsedRealtimeMs = SystemClock.elapsedRealtime(),
                    lastBootCount = prefs.getCurrentBootCount(),
                    driftCount = 0,
                    lastAllowedIndex = 0,
                    strictMode = strict
                )
                prefs.saveActiveSession(newState)
                activateFromState(newState, launchFirstApp = true)
            }
        }
        return if (isRunning) START_STICKY else START_NOT_STICKY
    }

    private fun startForegroundCompat(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceCompat.startForeground(
                    this,
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (_: Exception) {
            try {
                startForeground(NOTIF_ID, notification)
            } catch (_: Exception) {
            }
        }
    }

    private fun activateFromState(state: ActiveSessionState, launchFirstApp: Boolean) {
        val expanded = PackageGuardHelper.expandAllowedPackages(this, state.allowedPackages, state.linkedPackages)
        allowedPackages = expanded.userPackages
        linkedPackages = expanded.linkedBrowserPackages
        effectiveAllowedPackages = expanded.effectivePackages
        currentAllowedIndex = state.lastAllowedIndex.coerceIn(0, (allowedPackages.size - 1).coerceAtLeast(0))
        sessionSubject = state.subject
        totalSeconds = state.totalSeconds
        startWallMs = state.startWallMs
        endWallMs = state.endWallMs
        strictMode = state.strictMode
        driftCount = state.driftCount
        lastRedirectMs = 0L
        lastKnownFgPkg = allowedPackages.getOrNull(currentAllowedIndex)
        sessionFinalized = false
        heartbeatCounter = 0

        val remSec = (prefs.computeSafeRemainingMs(state) / 1000L).toInt().coerceAtLeast(0)
        isRunning = true
        activeSubject = sessionSubject
        remainingSeconds = remSec
        activeTotalSeconds = totalSeconds
        currentDrifts = driftCount
        activeAllowedCount = allowedPackages.size
        activeStrictMode = strictMode

        startForegroundCompat(buildNotification(remSec))
        scheduleWatchdogRevive(WATCHDOG_INTERVAL_MS)

        if (isUserUnlocked()) {
            if (prefs.stealthEnabled && Settings.canDrawOverlays(this)) {
                showStealthOverlay()
            }
            if (launchFirstApp && allowedPackages.isNotEmpty()) {
                launchPackageOrHome(allowedPackages[currentAllowedIndex])
            }
        }

        handler.removeCallbacks(tickRunnable)
        handler.postDelayed(tickRunnable, 200L)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // If user swipes Muaskar from Recents during an active session, schedule instant watchdog revive!
        if (prefs.hasUnexpiredActiveSession()) {
            scheduleWatchdogRevive(delayMs = 1200L)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val view = stealthView ?: return
        val params = stealthParams ?: return
        params.y = fractionToPixelY(prefs.stealthYFraction)
        try {
            windowManager.updateViewLayout(view, params)
        } catch (_: Exception) {
        }
        removePickerOverlay()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        handler.removeCallbacks(tickRunnable)
        handler.removeCallbacks(dimRunnable)
        handler.removeCallbacks(autoClosePickerRunnable)
        handler.removeCallbacks(autoHideMiniTimerRunnable)
        handler.removeCallbacks(autoHideShieldRunnable)
        handler.removeCallbacks(endPreviewRunnable)
        cancelPendingGestures()
        removeStealthOverlay()
        removePickerOverlay()
        removeMiniTimerOverlay()
        removeShieldOverlay()

        if (receiverRegistered) {
            try {
                unregisterReceiver(systemEventReceiver)
            } catch (_: Exception) {
            }
            receiverRegistered = false
        }

        if (!sessionFinalized && prefs.hasUnexpiredActiveSession()) {
            // Unexpectedly stopped before session finished — keep state active & schedule immediate revive
            prefs.updateActiveSessionHeartbeat(
                remainingSeconds * 1000L,
                driftCount,
                currentAllowedIndex
            )
            scheduleWatchdogRevive(delayMs = 1500L)
        }
        isRunning = false
        isPreviewMode = false
        isPreviewing = false
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun scheduleWatchdogRevive(delayMs: Long) {
        try {
            val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pi = watchdogPendingIntent()
            val triggerAt = SystemClock.elapsedRealtime() + delayMs
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
                }
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            }
        } catch (_: Exception) {
            try {
                val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
                am.setAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + delayMs,
                    watchdogPendingIntent()
                )
            } catch (_: Exception) {
            }
        }
    }

    private fun cancelWatchdogRevive() {
        try {
            val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.cancel(watchdogPendingIntent())
        } catch (_: Exception) {
        }
    }

    private fun watchdogPendingIntent(): PendingIntent {
        val revive = Intent(this, BootReceiver::class.java).apply {
            action = ACTION_WATCHDOG_REVIVE
        }
        return PendingIntent.getBroadcast(
            this,
            777,
            revive,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun finishSession(completed: Boolean) {
        if (sessionFinalized) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        sessionFinalized = true
        handler.removeCallbacks(tickRunnable)
        handler.removeCallbacks(endPreviewRunnable)
        handler.removeCallbacks(autoHideShieldRunnable)
        isRunning = false
        isPreviewMode = false
        isPreviewing = false
        cancelWatchdogRevive()

        val state = prefs.getActiveSession()
        prefs.clearActiveSession()

        // Monotonic elapsed duration prevents clock-change corruption of study stats
        val effectiveDur = if (completed) {
            totalSeconds.coerceAtLeast(state?.totalSeconds ?: 0)
        } else {
            (totalSeconds - remainingSeconds).coerceIn(0, totalSeconds.coerceAtLeast(1))
        }
        if (effectiveDur >= 10) {
            val bd = FocusScoring.computeBreakdown(effectiveDur, driftCount)
            val record = SessionRecord(
                date = LocalDate.now().toString(),
                subject = sessionSubject.ifBlank { state?.subject.orEmpty() },
                durationSeconds = effectiveDur,
                driftCount = driftCount,
                focusScore = bd.finalScore,
                finishedAt = System.currentTimeMillis()
            )
            prefs.saveSession(record)
            prefs.saveLastSummary(record)
        }

        if (completed && prefs.soundEnabled && isUserUnlocked()) {
            playCompletionChime()
        }

        removeStealthOverlay()
        removePickerOverlay()
        removeMiniTimerOverlay()
        removeShieldOverlay()

        if (isUserUnlocked()) {
            val openHome = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(EXTRA_SESSION_FINISHED, true)
            }
            try {
                startActivity(openHome)
            } catch (_: Exception) {
            }
        }

        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun checkForegroundApp(nowMs: Long) {
        val fgPkg = getCurrentForegroundPackage(nowMs) ?: return
        lastKnownFgPkg = fgPkg
        if (PackageGuardHelper.isPackageAllowedNow(this, fgPkg, effectiveAllowedPackages)) {
            val idx = allowedPackages.indexOf(fgPkg)
            if (idx >= 0) currentAllowedIndex = idx
            removeShieldOverlay()
            return
        }
        val isTamper = FocusScoring.TAMPER_PACKAGES.contains(fgPkg)
        handleBlockedAttempt(fgPkg, isTamper, nowMs)
    }

    private fun handleBlockedAttempt(blockedPkg: String, isTamper: Boolean, nowMs: Long) {
        if (!isTamper && PackageGuardHelper.isPkgSparedByGrace(blockedPkg, effectiveAllowedPackages)) return
        if (nowMs - lastRedirectMs < REDIRECT_COOLDOWN_MS) return
        lastRedirectMs = nowMs
        driftCount++
        currentDrifts = driftCount
        prefs.updateActiveSessionHeartbeat(remainingSeconds * 1000L, driftCount, currentAllowedIndex, nowMs)

        if (isTamper) {
            buzzTamperWarning()
        }

        // Immediately cover the screen with the Lock Shield so the user never sees distracting content
        if (Settings.canDrawOverlays(this) && isUserUnlocked()) {
            showShieldOverlay(isTamper)
        }

        val fallbackPkg = allowedPackages.getOrNull(currentAllowedIndex) ?: allowedPackages.firstOrNull()
        if (!fallbackPkg.isNullOrBlank() && fallbackPkg != blockedPkg) {
            handler.postDelayed({
                if (isRunning && isUserUnlocked()) launchPackageOrHome(fallbackPkg)
            }, 100L)
        }
    }

    private fun getCurrentForegroundPackage(nowMs: Long): String? {
        return try {
            val events = usageStatsManager.queryEvents(nowMs - 15_000L, nowMs)
            val event = UsageEvents.Event()
            var lastPkg: String? = null
            var lastTime = 0L
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED && event.timeStamp >= lastTime) {
                    lastTime = event.timeStamp
                    lastPkg = event.packageName
                }
            }
            lastPkg ?: lastKnownFgPkg
        } catch (_: Exception) {
            lastKnownFgPkg
        }
    }

    private fun cycleToNextAllowedApp() {
        if (isPreviewMode) {
            showMiniTimerPill("✓ مكان الزر ممتاز! اسحبه لليمين أو اليسار")
            flashStealthButton()
            return
        }
        if (allowedPackages.isEmpty()) return
        if (allowedPackages.size == 1) {
            showMiniTimerPill()
            flashStealthButton()
            return
        }
        currentAllowedIndex = (currentAllowedIndex + 1) % allowedPackages.size
        val target = allowedPackages[currentAllowedIndex]
        lastKnownFgPkg = target
        removeShieldOverlay()
        buzzLight()
        launchPackageOrHome(target)
        flashStealthButton()
        showMiniTimerPill("↔ ${getAppLabel(target)}")
    }

    private fun launchPackageOrHome(pkg: String) {
        if (PackageGuardHelper.launchPackageSmart(this, pkg, allowedPackages)) {
            return
        }
        // Safe fallback if all allowed apps were uninstalled
        val home = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        try {
            startActivity(home)
        } catch (_: Exception) {
        }
    }

    private fun getAppLabel(pkg: String): String {
        return try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            pkg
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

    private fun getScreenHeightPx(): Int = resources.displayMetrics.heightPixels.coerceAtLeast(600)

    private fun fractionToPixelY(fraction: Float): Int {
        val h = getScreenHeightPx()
        val minY = (h * 0.08f).toInt()
        val maxY = (h * 0.85f).toInt()
        return (h * fraction).toInt().coerceIn(minY, maxY)
    }

    // ── Instant Edge-to-Edge Full-Screen Lock Shield Overlay ──
    @SuppressLint("InflateParams")
    private fun showShieldOverlay(isTamper: Boolean) {
        if (!Settings.canDrawOverlays(this) || !isUserUnlocked()) return
        val finishText = "تنتهي الساعة ${FocusScoring.formatFinishTimeFromNow(remainingSeconds)}"
        val existing = shieldView
        if (existing != null) {
            existing.findViewById<TextView>(R.id.tvShieldReason)?.setText(
                if (isTamper) R.string.shield_tamper_subtitle else R.string.shield_subtitle
            )
            existing.findViewById<TextView>(R.id.tvShieldTimer)?.text = FocusScoring.formatClock(remainingSeconds)
            existing.findViewById<TextView>(R.id.tvShieldDrifts)?.text = "محاولات الخروج: $driftCount · $finishText"
            handler.removeCallbacks(autoHideShieldRunnable)
            handler.postDelayed(autoHideShieldRunnable, 2400L)
            return
        }

        val view = LayoutInflater.from(this).inflate(R.layout.overlay_lock_shield, null)
        view.findViewById<TextView>(R.id.tvShieldReason)?.setText(
            if (isTamper) R.string.shield_tamper_subtitle else R.string.shield_subtitle
        )
        view.findViewById<TextView>(R.id.tvShieldTimer)?.text = FocusScoring.formatClock(remainingSeconds)
        view.findViewById<TextView>(R.id.tvShieldDrifts)?.text = "محاولات الخروج: $driftCount · $finishText"
        view.findViewById<View>(R.id.btnShieldReturn)?.setOnClickListener {
            removeShieldOverlay()
            val fallback = allowedPackages.getOrNull(currentAllowedIndex) ?: allowedPackages.firstOrNull()
            if (!fallback.isNullOrBlank()) launchPackageOrHome(fallback)
        }

        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        try {
            windowManager.addView(view, params)
            shieldView = view
            handler.removeCallbacks(autoHideShieldRunnable)
            handler.postDelayed(autoHideShieldRunnable, 2400L)
        } catch (_: Exception) {
        }
    }

    private fun removeShieldOverlay() {
        handler.removeCallbacks(autoHideShieldRunnable)
        shieldView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        shieldView = null
    }

    // ── Upgraded Cosmic Glass Edge Switcher (2D drag + smooth Left/Right edge snap) ──
    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    private fun showStealthOverlay() {
        if (!isUserUnlocked()) return
        removeStealthOverlay()
        val view = LayoutInflater.from(this).inflate(R.layout.overlay_hidden_switcher, null)
        var isLeft = prefs.stealthEdge == "left"
        val handle = view.findViewById<View>(R.id.stealthHandle)

        @SuppressLint("RtlHardcoded")
        fun applyHandleSide(left: Boolean) {
            handle?.let { h ->
                h.setBackgroundResource(if (left) R.drawable.bg_edge_handle_left else R.drawable.bg_edge_handle_right)
                val hlp = h.layoutParams as? FrameLayout.LayoutParams
                if (hlp != null) {
                    hlp.gravity = (if (left) Gravity.LEFT else Gravity.RIGHT) or Gravity.CENTER_VERTICAL
                    h.layoutParams = hlp
                }
            }
        }
        applyHandleSide(isLeft)
        view.alpha = (prefs.stealthOpacityPercent / 100f).coerceIn(0f, 0.85f)

        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            @SuppressLint("RtlHardcoded")
            gravity = Gravity.LEFT or Gravity.TOP
            val screenW = resources.displayMetrics.widthPixels.coerceAtLeast(320)
            val estW = dp(28)
            x = if (isLeft) 0 else (screenW - estW).coerceAtLeast(0)
            y = fractionToPixelY(prefs.stealthYFraction)
        }

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var dragging = false
        var longPressTriggered = false

        val longPressAction = Runnable {
            if (!dragging && !isPreviewMode) {
                longPressTriggered = true
                buzzLight()
                showPickerOverlay()
            }
        }
        pendingLongPress = longPressAction

        view.setOnTouchListener { _, event ->
            val screenW = resources.displayMetrics.widthPixels.coerceAtLeast(320)
            val screenH = getScreenHeightPx()
            val handleW = view.width.takeIf { it > 0 } ?: dp(28)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    dragging = false
                    longPressTriggered = false
                    handler.removeCallbacks(dimRunnable)
                    view.animate().alpha(0.88f).scaleX(1.12f).scaleY(1.04f).setDuration(110).start()
                    handler.postDelayed(longPressAction, 460L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dy) > touchSlop || abs(dx) > touchSlop) {
                        dragging = true
                        handler.removeCallbacks(longPressAction)
                    }
                    if (dragging) {
                        val minY = (screenH * 0.08f).toInt()
                        val maxY = (screenH * 0.84f).toInt()
                        params.x = (initialX + dx).coerceIn(0, (screenW - handleW).coerceAtLeast(0))
                        params.y = (initialY + dy).coerceIn(minY, maxY)
                        isLeft = event.rawX < (screenW / 2f)
                        applyHandleSide(isLeft)
                        try {
                            windowManager.updateViewLayout(view, params)
                        } catch (_: Exception) {
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPressAction)
                    view.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
                    if (dragging) {
                        val snapLeft = event.rawX < (screenW / 2f)
                        val targetX = if (snapLeft) 0 else (screenW - handleW).coerceAtLeast(0)
                        isLeft = snapLeft
                        prefs.stealthEdge = if (snapLeft) "left" else "right"
                        prefs.stealthYFraction = params.y.toFloat() / screenH.toFloat()
                        applyHandleSide(snapLeft)
                        buzzLight()
                        edgeSnapAnimator?.cancel()
                        edgeSnapAnimator = ValueAnimator.ofInt(params.x, targetX).apply {
                            duration = 200L
                            interpolator = DecelerateInterpolator()
                            addUpdateListener { va ->
                                if (stealthView === view && view.isAttachedToWindow) {
                                    params.x = va.animatedValue as Int
                                    try {
                                        windowManager.updateViewLayout(view, params)
                                    } catch (_: Exception) {
                                    }
                                }
                            }
                            start()
                        }
                    } else if (!longPressTriggered) {
                        val now = System.currentTimeMillis()
                        if (now - lastTapMs < 300L) {
                            lastTapMs = 0L
                            pendingSingleTap?.let { handler.removeCallbacks(it) }
                            pendingSingleTap = null
                            if (!isPreviewMode) {
                                buzzLight()
                                showMiniTimerPill()
                            } else {
                                showMiniTimerPill("✓ يمكنك سحب الزر لأي حافة أو ارتفاع")
                            }
                        } else {
                            lastTapMs = now
                            val singleTap = Runnable {
                                if (lastTapMs == now) {
                                    cycleToNextAllowedApp()
                                }
                            }
                            pendingSingleTap?.let { handler.removeCallbacks(it) }
                            pendingSingleTap = singleTap
                            handler.postDelayed(singleTap, 270L)
                        }
                    }
                    scheduleDim()
                    true
                }
                else -> false
            }
        }

        try {
            windowManager.addView(view, params)
            stealthView = view
            stealthParams = params
        } catch (_: Exception) {
        }
    }

    private fun flashStealthButton() {
        handler.removeCallbacks(dimRunnable)
        stealthView?.animate()?.alpha(0.88f)?.setDuration(110)?.start()
        scheduleDim()
    }

    private fun scheduleDim() {
        handler.removeCallbacks(dimRunnable)
        handler.postDelayed(dimRunnable, 1750L)
    }

    private fun cancelPendingGestures() {
        pendingLongPress?.let { handler.removeCallbacks(it) }
        pendingSingleTap?.let { handler.removeCallbacks(it) }
        pendingLongPress = null
        pendingSingleTap = null
    }

    /** Sleek floating mini timer pill shown on double-tap or app switch (no raw Toast!). */
    @SuppressLint("InflateParams")
    private fun showMiniTimerPill(customSubtitle: String? = null) {
        if (!Settings.canDrawOverlays(this) || !isUserUnlocked()) return
        removeMiniTimerOverlay()
        val view = LayoutInflater.from(this).inflate(R.layout.overlay_mini_timer, null)
        val clock = view.findViewById<TextView>(R.id.tvMiniClock)
        val meta = view.findViewById<TextView>(R.id.tvMiniMeta)
        val pb = view.findViewById<ProgressBar>(R.id.pbMiniProgress)
        if (isPreviewMode) {
            clock.text = "معاينة الزر"
            meta.text = customSubtitle ?: "ضغطة للتبديل · مطولة للقائمة"
            pb.progress = 100
        } else {
            clock.text = FocusScoring.formatClock(remainingSeconds)
            val fin = FocusScoring.formatFinishTimeFromNow(remainingSeconds)
            meta.text = customSubtitle ?: listOfNotNull(
                sessionSubject.takeIf { it.isNotBlank() },
                fin.takeIf { it.isNotBlank() }?.let { "ينتهي $it" }
            ).joinToString(" · ").ifBlank { "جلسة تركيز نشطة" }
            val pct = if (totalSeconds > 0) {
                (((totalSeconds - remainingSeconds).toFloat() / totalSeconds.toFloat()) * 100f).toInt().coerceIn(0, 100)
            } else 0
            pb.progress = pct
        }

        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            @SuppressLint("RtlHardcoded")
            gravity = (if (prefs.stealthEdge == "left") Gravity.LEFT else Gravity.RIGHT) or Gravity.TOP
            x = dp(24)
            y = fractionToPixelY(prefs.stealthYFraction).coerceAtMost((getScreenHeightPx() * 0.72f).toInt())
        }

        view.alpha = 0f
        try {
            windowManager.addView(view, params)
            miniTimerView = view
            view.animate().alpha(1f).setDuration(180).start()
            handler.removeCallbacks(autoHideMiniTimerRunnable)
            handler.postDelayed(autoHideMiniTimerRunnable, 2900L)
        } catch (_: Exception) {
        }
    }

    private fun removeMiniTimerOverlay() {
        handler.removeCallbacks(autoHideMiniTimerRunnable)
        miniTimerView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        miniTimerView = null
    }

    @SuppressLint("InflateParams")
    private fun showPickerOverlay() {
        removePickerOverlay()
        removeMiniTimerOverlay()
        if (!Settings.canDrawOverlays(this) || !isUserUnlocked()) return
        val panel = LayoutInflater.from(this).inflate(R.layout.overlay_app_picker, null)
        panel.findViewById<TextView>(R.id.tvOverlayTimer).text = FocusScoring.formatClock(remainingSeconds)
        panel.findViewById<TextView>(R.id.tvOverlaySubtitle).text =
            sessionSubject.ifBlank { "اختر تطبيق المذاكرة" }
        panel.findViewById<View>(R.id.btnClosePicker).setOnClickListener { removePickerOverlay() }
        panel.findViewById<View>(R.id.btnPickerOpenHome).setOnClickListener {
            removePickerOverlay()
            val home = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            try {
                startActivity(home)
            } catch (_: Exception) {
            }
        }

        val list = panel.findViewById<LinearLayout>(R.id.llPickerApps)
        if (allowedPackages.size > 5) {
            val sv = panel.findViewById<View>(R.id.svPickerApps)
            sv.layoutParams = sv.layoutParams.apply {
                height = dp(250)
            }
        }
        allowedPackages.forEachIndexed { idx, pkg ->
            val isActive = idx == currentAllowedIndex
            val webInfo = PackageGuardHelper.inspectWebApp(this, pkg)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                if (isActive) {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(12).toFloat()
                        setColor(Color.parseColor("#337C3AED"))
                        setStroke(dp(1), Color.parseColor("#88A78BFA"))
                    }
                }
                setOnClickListener {
                    currentAllowedIndex = idx
                    lastKnownFgPkg = pkg
                    removePickerOverlay()
                    removeShieldOverlay()
                    buzzLight()
                    launchPackageOrHome(pkg)
                    showMiniTimerPill("↔ ${getAppLabel(pkg)}")
                }
            }
            val iconView = ImageView(this).apply {
                val icon = try {
                    packageManager.getApplicationIcon(pkg)
                } catch (_: Exception) {
                    null
                }
                setImageDrawable(icon)
            }
            row.addView(iconView, LinearLayout.LayoutParams(dp(28), dp(28)))

            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }
            val titleView = TextView(this).apply {
                text = getAppLabel(pkg)
                setTextColor(if (isActive) Color.parseColor("#EDE9FE") else Color.parseColor("#E5E7EB"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            col.addView(titleView)
            if (webInfo.isWebApp) {
                val badge = TextView(this).apply {
                    text = "منصة ويب · مترابط تلقائياً"
                    setTextColor(Color.parseColor("#34D399"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.8f)
                }
                col.addView(badge)
            }
            val colLp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
            }
            row.addView(col, colLp)

            if (isActive) {
                val dot = TextView(this).apply {
                    text = "●"
                    setTextColor(Color.parseColor("#A78BFA"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                }
                row.addView(dot)
            }

            val rowLp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(4) }
            list.addView(row, rowLp)
        }

        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            @SuppressLint("RtlHardcoded")
            gravity = (if (prefs.stealthEdge == "left") Gravity.LEFT else Gravity.RIGHT) or Gravity.TOP
            x = dp(14)
            y = fractionToPixelY(prefs.stealthYFraction).coerceAtMost((getScreenHeightPx() * 0.54f).toInt())
        }

        try {
            windowManager.addView(panel, params)
            pickerView = panel
            handler.removeCallbacks(autoClosePickerRunnable)
            handler.postDelayed(autoClosePickerRunnable, 6000L)
        } catch (_: Exception) {
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    private fun removeStealthOverlay() {
        edgeSnapAnimator?.cancel()
        edgeSnapAnimator = null
        cancelPendingGestures()
        stealthView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        stealthView = null
        stealthParams = null
    }

    private fun removePickerOverlay() {
        handler.removeCallbacks(autoClosePickerRunnable)
        pickerView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        pickerView = null
    }

    private fun buzzLight() {
        try {
            val vib = getVibrator()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createOneShot(25L, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(25L)
            }
        } catch (_: Exception) {
        }
    }

    private fun buzzTamperWarning() {
        try {
            val vib = getVibrator()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 60, 50, 80), -1))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(longArrayOf(0, 60, 50, 80), -1)
            }
        } catch (_: Exception) {
        }
    }

    private fun getVibrator(): Vibrator {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            vm.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
    }

    private fun playCompletionChime() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70)
            tg.startTone(ToneGenerator.TONE_PROP_ACK, 300)
            handler.postDelayed({
                try {
                    tg.release()
                } catch (_: Exception) {
                }
            }, 450L)
        } catch (_: Exception) {
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(remSeconds: Int): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = if (sessionSubject.isNotBlank()) "🔒 تركيز: $sessionSubject" else "🔒 القفل الصارم نشط"
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_muaskar_notif)
            .setContentTitle(title)
            .setContentText("المتبقي: ${FocusScoring.formatClock(remSeconds)} · الخروج: $driftCount")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)

        // Strict Mode hides the Stop action completely until timer ends!
        if (!strictMode) {
            val stopIntent = PendingIntent.getService(
                this,
                1,
                Intent(this, FocusLockService::class.java).apply { action = ACTION_STOP },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, getString(R.string.stop_focus), stopIntent)
        }
        return builder.build()
    }

    private fun updateNotification(remSeconds: Int) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification(remSeconds))
        } catch (_: Exception) {
        }
    }

    companion object {
        const val ACTION_START = "com.muaskar.focus.ACTION_START"
        const val ACTION_STOP = "com.muaskar.focus.ACTION_STOP"
        const val ACTION_RESUME = "com.muaskar.focus.ACTION_RESUME"
        const val ACTION_INTERCEPT_BLOCKED = "com.muaskar.focus.ACTION_INTERCEPT_BLOCKED"
        const val ACTION_UPDATE_STEALTH = "com.muaskar.focus.ACTION_UPDATE_STEALTH"
        const val ACTION_PREVIEW_STEALTH = "com.muaskar.focus.ACTION_PREVIEW_STEALTH"
        const val ACTION_WATCHDOG_REVIVE = "com.muaskar.focus.ACTION_WATCHDOG_REVIVE"

        const val EXTRA_ALLOWED_PACKAGES = "extra_allowed_packages"
        const val EXTRA_SUBJECT = "extra_subject"
        const val EXTRA_DURATION_MIN = "extra_duration_min"
        const val EXTRA_STRICT_MODE = "extra_strict_mode"
        const val EXTRA_SESSION_FINISHED = "extra_session_finished"
        const val EXTRA_BLOCKED_PKG = "extra_blocked_pkg"
        const val EXTRA_IS_TAMPER = "extra_is_tamper"
        const val EXTRA_LAUNCH_ALLOWED_NOW = "extra_launch_allowed_now"

        private const val CHANNEL_ID = "muaskar_focus_lock"
        private const val NOTIF_ID = 1001
        private const val POLL_INTERVAL_MS = 200L
        private const val REDIRECT_COOLDOWN_MS = 600L
        private const val WATCHDOG_INTERVAL_MS = 45_000L

        @Volatile private var instance: FocusLockService? = null
        @Volatile var isRunning: Boolean = false
        @Volatile var isPreviewing: Boolean = false
        @Volatile var activeSubject: String = ""
        @Volatile var remainingSeconds: Int = 0
        @Volatile var activeTotalSeconds: Int = 1
        @Volatile var currentDrifts: Int = 0
        @Volatile var activeAllowedCount: Int = 0
        @Volatile var activeStrictMode: Boolean = true

        /** Zero-latency direct trigger called from FocusAccessibilityService. */
        fun showShieldInstant(isTamper: Boolean) {
            val svc = instance ?: return
            svc.handler.post {
                if (isRunning) svc.showShieldOverlay(isTamper)
            }
        }
    }
}
