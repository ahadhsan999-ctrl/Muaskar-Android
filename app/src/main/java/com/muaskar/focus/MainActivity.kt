package com.muaskar.focus

import android.Manifest
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.EditText
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.muaskar.focus.audio.AmbientSoundEngine
import com.muaskar.focus.databinding.ActivityMainBinding
import com.muaskar.focus.model.AppEntry
import com.muaskar.focus.model.FocusMottos
import com.muaskar.focus.model.FocusProfile
import com.muaskar.focus.model.FocusRankLadder
import com.muaskar.focus.model.FocusScoring
import com.muaskar.focus.model.PackageGuardHelper
import com.muaskar.focus.receiver.FocusDeviceAdminReceiver
import com.muaskar.focus.service.FocusAccessibilityService
import com.muaskar.focus.service.FocusLockService
import com.muaskar.focus.storage.FocusPrefs
import com.muaskar.focus.ui.AppListAdapter
import com.muaskar.focus.ui.MoodPalette
import com.muaskar.focus.ui.MoodTheme
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private lateinit var prefs: FocusPrefs
    private lateinit var adapter: AppListAdapter
    private val soundEngine = AmbientSoundEngine()
    private val uiHandler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newSingleThreadExecutor()

    private var selectedOnlyFilter = false
    private var currentTab = TAB_SESSION
    private var selectedDurationMin = 50
    private var lastRenderedAllowedList: List<String> = emptyList()
    private val presetChips = mutableMapOf<Int, TextView>()
    private var currentMood: MoodTheme = MoodPalette.NEBULA
    private var mottoIndex = 0
    private var tickCount = 0
    private var todayMinutesCache = 0

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshPermissionUI() }

    private val uiTick = object : Runnable {
        override fun run() {
            tickCount++
            updateLiveClockAndGreeting()
            syncActiveSessionUI()
            if (tickCount % 20 == 0 && b.setupFocusView.visibility == View.VISIBLE) {
                b.dialSetup.invalidate()
                updateTimelineForecast()
            }
            uiHandler.postDelayed(this, 500L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = FocusPrefs(this)
        AppCompatDelegate.setDefaultNightMode(
            if (prefs.darkTheme) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        )
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        currentMood = MoodPalette.byId(prefs.moodTheme)
        setupHeaderAndTheme()
        setupBottomNav()
        setupFocusTab()
        setupSoundscapeMixer()
        setupPlanTab()
        setupAppsAndStealthTab()
        setupStatsAndPermissionsTab()
        applyMoodTheme(currentMood)

        ensureServiceAliveIfSessionActive()
        selectTab(TAB_SESSION)
        if (!prefs.hasSeenWelcome) {
            showWelcomeDialog(markSeen = true)
        }
        maybeShowLastSummary()
    }

    override fun onResume() {
        super.onResume()
        ensureServiceAliveIfSessionActive()
        refreshPermissionUI()
        refreshPlanTab()
        refreshStatsAndHeatmap()
        refreshGoalsUI()
        syncActiveSessionUI()
        maybeShowLastSummary()
        updateLiveClockAndGreeting()
        uiHandler.removeCallbacks(uiTick)
        uiHandler.post(uiTick)
    }

    override fun onPause() {
        uiHandler.removeCallbacks(uiTick)
        super.onPause()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(uiTick)
        soundEngine.stop()
        bgExecutor.shutdownNow()
        super.onDestroy()
    }

    /** Auto-recovers the lock service immediately if an unexpired strict session exists in storage. */
    private fun ensureServiceAliveIfSessionActive() {
        if (prefs.hasUnexpiredActiveSession() && !FocusLockService.isRunning) {
            val resume = Intent(this, FocusLockService::class.java).apply {
                action = FocusLockService.ACTION_RESUME
            }
            try {
                ContextCompat.startForegroundService(this, resume)
            } catch (_: Exception) {
            }
        }
    }

    private fun setupHeaderAndTheme() {
        b.btnBreathing.setOnClickListener { showBreathingDialog() }
        b.btnInfo.setOnClickListener { showWelcomeDialog(markSeen = false) }
        b.btnToggleTheme.setOnClickListener {
            val nextDark = !prefs.darkTheme
            prefs.darkTheme = nextDark
            AppCompatDelegate.setDefaultNightMode(
                if (nextDark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
            )
        }
    }

    private fun applyMoodTheme(theme: MoodTheme) {
        currentMood = theme
        prefs.moodTheme = theme.id
        val density = resources.displayMetrics.density
        if (prefs.darkTheme) {
            b.rootContainer.setBackgroundColor(theme.bgRoot)
            b.headerBar.setBackgroundColor(theme.bgCard)
            b.cardHeroDial.background = MoodPalette.makeHeroCardBg(theme, 22f, density)
            b.cardActiveHero.background = MoodPalette.makeHeroCardBg(theme, 22f, density)
            b.cardPlanHero.background = MoodPalette.makeHeroCardBg(theme, 22f, density)
            b.cardRankLadder.background = MoodPalette.makeHeroCardBg(theme, 22f, density)
        }
        b.btnStartLock.background = MoodPalette.makePrimaryButtonBg(theme, 16f, density)
        b.btnStartPriorityTask.background = MoodPalette.makePrimaryButtonBg(theme, 14f, density)
        b.btnAddTask.background = MoodPalette.makePrimaryButtonBg(theme, 12f, density)
        b.btnSaveWeeklyGoal.background = MoodPalette.makePrimaryButtonBg(theme, 12f, density)
        b.dialSetup.setMoodTheme(theme)
        b.dialActive.setMoodTheme(theme)
        b.tvLiveClock.setTextColor(theme.accent)

        val moodButtons = mapOf(
            "nebula" to b.btnMoodNebula,
            "aurora" to b.btnMoodAurora,
            "ember" to b.btnMoodEmber,
            "crystal" to b.btnMoodCrystal
        )
        val idleText = ContextCompat.getColor(this, R.color.text_2)
        moodButtons.forEach { (id, tv) ->
            val active = id == theme.id
            if (active) {
                tv.background = MoodPalette.makePrimaryButtonBg(theme, 14f, density)
                tv.setTextColor(Color.WHITE)
            } else {
                tv.setBackgroundResource(R.drawable.bg_stat_tile)
                tv.setTextColor(idleText)
            }
        }
        highlightDurationPreset(selectedDurationMin)
        refreshSoundButtonsUI()
        refreshStatsAndHeatmap()
    }

    private fun updateLiveClockAndGreeting() {
        val now = LocalTime.now()
        val fmt = DateTimeFormatter.ofPattern("HH:mm:ss")
        b.tvLiveClock.text = now.format(fmt)

        val hour = now.hour
        val baseGreet = when {
            hour in 4..11 -> "صباح الإنجاز"
            hour in 12..16 -> "نهارك تركيز"
            hour in 17..21 -> "مساء الهمة"
            else -> "تركيز الليل الهادئ"
        }
        val name = prefs.studentName.trim()
        b.tvGreeting.text = if (name.isNotEmpty()) "$baseGreet يا $name ✨" else "$baseGreet يا بطل ✨"
        val todayMin = todayMinutesCache
        b.tvReadiness.text = when {
            todayMin == 0 -> "جاهز لبدء أول جلسة اليوم"
            todayMin < 60 -> "أنجزت $todayMin دقيقة اليوم · استمر!"
            else -> "أداء قوي: ${FocusScoring.formatCompactDuration(todayMin)} اليوم 🔥"
        }
    }

    /** Fullscreen 32s 4-4-4 Box Breathing warmup dialog matching desktop V6. */
    private fun showBreathingDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_breathing, null)
        val orb = view.findViewById<View>(R.id.breathOrb)
        val ring = view.findViewById<View>(R.id.breathRingOuter)
        val tvCount = view.findViewById<TextView>(R.id.tvBreathCount)
        val tvPhase = view.findViewById<TextView>(R.id.tvBreathPhase)
        val density = resources.displayMetrics.density
        orb.background = MoodPalette.makePrimaryButtonBg(currentMood, 999f, density)

        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        var active = true
        var sec = 0
        val phaseNames = listOf("شهيق عميق…", "احبس النفس…", "زفير هادئ…", "ثبات وهدوء…")
        val breathHandler = Handler(Looper.getMainLooper())
        val step = object : Runnable {
            override fun run() {
                if (!active || !dialog.isShowing) return
                val phaseIdx = (sec / 4) % 4
                val rem = 4 - (sec % 4)
                tvPhase.text = phaseNames[phaseIdx]
                tvCount.text = rem.toString()

                if (sec % 4 == 0) {
                    val targetScale = when (phaseIdx) {
                        0 -> 1.42f
                        1 -> 1.42f
                        2 -> 0.82f
                        else -> 0.82f
                    }
                    val anim = AnimatorSet().apply {
                        playTogether(
                            ObjectAnimator.ofFloat(orb, View.SCALE_X, targetScale),
                            ObjectAnimator.ofFloat(orb, View.SCALE_Y, targetScale),
                            ObjectAnimator.ofFloat(ring, View.SCALE_X, if (phaseIdx < 2) 1.18f else 0.92f),
                            ObjectAnimator.ofFloat(ring, View.SCALE_Y, if (phaseIdx < 2) 1.18f else 0.92f)
                        )
                        duration = 3800L
                        interpolator = AccelerateDecelerateInterpolator()
                    }
                    anim.start()
                }
                sec++
                if (sec >= 32) {
                    tvPhase.text = "جاهز للتركيز العميق! ✨"
                    tvCount.text = "✓"
                    return
                }
                breathHandler.postDelayed(this, 1000L)
            }
        }
        view.findViewById<View>(R.id.btnCloseBreath).setOnClickListener {
            active = false
            breathHandler.removeCallbacksAndMessages(null)
            dialog.dismiss()
        }
        dialog.setOnDismissListener {
            active = false
            breathHandler.removeCallbacksAndMessages(null)
        }
        dialog.show()
        breathHandler.post(step)
    }

    private fun showWelcomeDialog(markSeen: Boolean) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_welcome, null)
        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .setCancelable(!markSeen)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        view.findViewById<View>(R.id.btnWelcomeStart).setOnClickListener {
            if (markSeen) prefs.hasSeenWelcome = true
            dialog.dismiss()
        }
        dialog.show()
        val dialogWidth = (resources.displayMetrics.widthPixels * 0.92f).toInt()
        val dialogHeight = (resources.displayMetrics.heightPixels * 0.78f).toInt()
        dialog.window?.setLayout(dialogWidth, dialogHeight)
    }

    private fun setupBottomNav() {
        b.navSession.setOnClickListener { selectTab(TAB_SESSION) }
        b.navPlan.setOnClickListener { selectTab(TAB_PLAN) }
        b.navApps.setOnClickListener { selectTab(TAB_APPS) }
        b.navStats.setOnClickListener { selectTab(TAB_STATS) }
    }

    private fun selectTab(tab: Int) {
        currentTab = tab
        b.pageSession.visibility = if (tab == TAB_SESSION) View.VISIBLE else View.GONE
        b.pagePlan.visibility = if (tab == TAB_PLAN) View.VISIBLE else View.GONE
        b.pageApps.visibility = if (tab == TAB_APPS) View.VISIBLE else View.GONE
        b.pageStats.visibility = if (tab == TAB_STATS) View.VISIBLE else View.GONE

        val activeColor = currentMood.accent
        val idleColor = ContextCompat.getColor(this, R.color.text_3)

        b.navSession.setBackgroundResource(if (tab == TAB_SESSION) R.drawable.bg_nav_active else 0)
        b.navPlan.setBackgroundResource(if (tab == TAB_PLAN) R.drawable.bg_nav_active else 0)
        b.navApps.setBackgroundResource(if (tab == TAB_APPS) R.drawable.bg_nav_active else 0)
        b.navStats.setBackgroundResource(if (tab == TAB_STATS) R.drawable.bg_nav_active else 0)

        b.tvNavSession.setTextColor(if (tab == TAB_SESSION) activeColor else idleColor)
        b.tvNavPlan.setTextColor(if (tab == TAB_PLAN) activeColor else idleColor)
        b.tvNavApps.setTextColor(if (tab == TAB_APPS) activeColor else idleColor)
        b.tvNavStats.setTextColor(if (tab == TAB_STATS) activeColor else idleColor)

        if (tab == TAB_PLAN) refreshPlanTab()
        if (tab == TAB_STATS) {
            refreshStatsAndHeatmap()
            refreshGoalsUI()
        }
    }

    // ── TAB 1: V6 Command Stage & Interactive 60-Tick Orbital Dial ──
    private fun setupFocusTab() {
        b.btnMoodNebula.setOnClickListener { applyMoodTheme(MoodPalette.NEBULA) }
        b.btnMoodAurora.setOnClickListener { applyMoodTheme(MoodPalette.AURORA) }
        b.btnMoodEmber.setOnClickListener { applyMoodTheme(MoodPalette.EMBER) }
        b.btnMoodCrystal.setOnClickListener { applyMoodTheme(MoodPalette.CRYSTAL) }

        b.tvMotto.text = FocusMottos.LIST[mottoIndex]
        b.tvMotto.setOnClickListener {
            mottoIndex = (mottoIndex + 1) % FocusMottos.LIST.size
            b.tvMotto.text = FocusMottos.LIST[mottoIndex]
        }

        b.btnFixPermissions.setOnClickListener { selectTab(TAB_STATS) }
        b.cardSelectedAppsShortcut.setOnClickListener { selectTab(TAB_APPS) }

        b.etSubject.setText(prefs.lastSubject)
        selectedDurationMin = prefs.lastDurationMinutes.coerceIn(1, 720)

        b.dialActive.interactive = false
        b.dialSetup.interactive = true
        b.dialSetup.setMinutes(selectedDurationMin, notify = false)
        b.dialSetup.onMinutesChanged = { minutes ->
            selectedDurationMin = minutes
            prefs.lastDurationMinutes = minutes
            highlightDurationPreset(minutes)
            updateTimelineForecast()
        }

        b.btnDurPlus5.setOnClickListener { applySelectedDuration((selectedDurationMin + 5).coerceAtMost(720)) }
        b.btnDurMinus5.setOnClickListener { applySelectedDuration((selectedDurationMin - 5).coerceAtLeast(5)) }
        b.btnDurPlus15.setOnClickListener { applySelectedDuration((selectedDurationMin + 15).coerceAtMost(720)) }
        b.btnDurMinus15.setOnClickListener { applySelectedDuration((selectedDurationMin - 15).coerceAtLeast(5)) }

        b.btnBlueprint25.setOnClickListener { applySelectedDuration(25) }
        b.btnBlueprint50.setOnClickListener { applySelectedDuration(50) }
        b.btnBlueprint90.setOnClickListener { applySelectedDuration(90) }
        b.btnBlueprint120.setOnClickListener { applySelectedDuration(120) }

        buildDurationChips()
        highlightDurationPreset(selectedDurationMin)
        updateTimelineForecast()

        b.btnCustomDuration.setOnClickListener { showCustomDurationDialog() }

        b.swStrictMode.isChecked = prefs.strictModeDefault
        b.swStrictMode.setOnCheckedChangeListener { _, checked -> prefs.strictModeDefault = checked }

        b.btnSaveProfile.setOnClickListener {
            val chosen = prefs.selectedPackages.toList()
            if (chosen.isEmpty()) {
                Toast.makeText(this, getString(R.string.select_one_app), Toast.LENGTH_SHORT).show()
                selectTab(TAB_APPS)
                return@setOnClickListener
            }
            val inp = EditText(this).apply {
                hint = "مثال: مذاكرة رياضيات"
                setText(b.etSubject.text.toString().trim().take(28))
            }
            AlertDialog.Builder(this)
                .setTitle("حفظ وضع سريع")
                .setView(inp)
                .setPositiveButton("حفظ") { _, _ ->
                    val name = inp.text.toString().trim()
                    if (name.isNotEmpty()) {
                        prefs.saveProfile(
                            FocusProfile(
                                name = name,
                                subject = b.etSubject.text.toString().trim(),
                                durationMinutes = selectedDurationMin.coerceIn(1, 720),
                                packages = chosen
                            )
                        )
                        renderProfiles()
                        Toast.makeText(this, "تم حفظ الوضع «$name»", Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton("إلغاء", null)
                .show()
        }
        renderProfiles()
        updateAppsSummaryCount()

        b.btnStartLock.setOnClickListener { onStartLockClicked() }
        b.btnStopNonStrict.setOnClickListener {
            startService(Intent(this, FocusLockService::class.java).apply {
                action = FocusLockService.ACTION_STOP
            })
        }
    }

    private fun updateTimelineForecast() {
        val nowStr = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
        val finStr = FocusScoring.formatFinishTimeFromNow(selectedDurationMin * 60)
        b.tvTimelineForecast.text = "الآن $nowStr  ←  تنتهي $finStr"
        val goal = prefs.dailyGoalMinutes.coerceAtLeast(15)
        val impactPct = ((selectedDurationMin.toDouble() / goal.toDouble()) * 100.0).toInt().coerceIn(1, 100)
        b.tvGoalImpact.text = "+$impactPct% للهدف"
    }

    // ── 100% Offline Ambient Soundscape Mixer ──
    private fun setupSoundscapeMixer() {
        val vol = prefs.soundVolume.coerceIn(0, 100)
        b.sbSoundVolume.progress = vol
        b.tvSoundVolLabel.text = "$vol%"
        b.sbSoundVolume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val p = progress.coerceIn(0, 100)
                prefs.soundVolume = p
                b.tvSoundVolLabel.text = "$p%"
                soundEngine.setVolume(p)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        val buttons = listOf(
            "off" to b.btnSoundOff,
            "rain" to b.btnSoundRain,
            "brown" to b.btnSoundBrown,
            "waves" to b.btnSoundWaves,
            "drone" to b.btnSoundDrone
        )
        buttons.forEach { (kind, tv) ->
            tv.setOnClickListener {
                prefs.soundKind = kind
                soundEngine.play(kind, prefs.soundVolume)
                refreshSoundButtonsUI()
            }
        }
        refreshSoundButtonsUI()
    }

    private fun refreshSoundButtonsUI() {
        val activeKind = soundEngine.getActiveKind()
        val density = resources.displayMetrics.density
        val idleText = ContextCompat.getColor(this, R.color.text_2)
        val buttons = listOf(
            "off" to b.btnSoundOff,
            "rain" to b.btnSoundRain,
            "brown" to b.btnSoundBrown,
            "waves" to b.btnSoundWaves,
            "drone" to b.btnSoundDrone
        )
        buttons.forEach { (kind, tv) ->
            if (kind == activeKind) {
                tv.background = MoodPalette.makePrimaryButtonBg(currentMood, 10f, density)
                tv.setTextColor(Color.WHITE)
            } else {
                tv.setBackgroundResource(R.drawable.bg_stat_tile)
                tv.setTextColor(idleText)
            }
        }
    }

    private fun buildDurationChips() {
        b.llDurationChips.removeAllViews()
        presetChips.clear()
        val presets = listOf(
            15 to "15 د",
            25 to "25 د",
            45 to "45 د",
            60 to "ساعة",
            90 to "ساعة ونص",
            120 to "ساعتين",
            180 to "3 ساعات"
        )
        presets.forEach { (min, label) ->
            val chip = TextView(this).apply {
                text = label
                textSize = 12f
                setPadding(dp(13), dp(7), dp(13), dp(7))
                setOnClickListener { applySelectedDuration(min) }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(8)
            }
            b.llDurationChips.addView(chip, lp)
            presetChips[min] = chip
        }
    }

    private fun applySelectedDuration(minutes: Int) {
        val clamped = minutes.coerceIn(1, 720)
        selectedDurationMin = clamped
        prefs.lastDurationMinutes = clamped
        b.dialSetup.setMinutes(clamped, notify = false)
        highlightDurationPreset(clamped)
        updateTimelineForecast()
    }

    private fun highlightDurationPreset(minutes: Int) {
        val density = resources.displayMetrics.density
        val idleText = ContextCompat.getColor(this, R.color.text_2)
        presetChips.forEach { (m, tv) ->
            val active = (m == minutes)
            if (active) {
                tv.background = MoodPalette.makePrimaryButtonBg(currentMood, 12f, density)
                tv.setTextColor(Color.WHITE)
            } else {
                tv.setBackgroundResource(R.drawable.bg_stat_tile)
                tv.setTextColor(idleText)
            }
        }
        val bpMap = mapOf(
            25 to b.btnBlueprint25,
            50 to b.btnBlueprint50,
            90 to b.btnBlueprint90,
            120 to b.btnBlueprint120
        )
        bpMap.forEach { (m, tv) ->
            if (m == minutes) {
                tv.background = MoodPalette.makePrimaryButtonBg(currentMood, 12f, density)
                tv.setTextColor(Color.WHITE)
            } else {
                tv.setBackgroundResource(R.drawable.bg_stat_tile)
                tv.setTextColor(idleText)
            }
        }
        b.btnCustomDuration.text = if (minutes > 180 || (!presetChips.containsKey(minutes) && !bpMap.containsKey(minutes))) {
            "⏱ المدة المختارة: ${FocusScoring.formatCompactDuration(minutes)} (اضغط للتعديل)"
        } else {
            getString(R.string.custom_duration_btn)
        }
    }

    private fun showCustomDurationDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_custom_duration, null)
        val npHours = view.findViewById<NumberPicker>(R.id.npHours)
        val npMinutes = view.findViewById<NumberPicker>(R.id.npMinutes)
        val tvPreview = view.findViewById<TextView>(R.id.tvCustomDurationPreview)

        npHours.minValue = 0
        npHours.maxValue = 12
        npHours.value = (selectedDurationMin / 60).coerceIn(0, 12)
        npHours.wrapSelectorWheel = false

        npMinutes.minValue = 0
        npMinutes.maxValue = 59
        npMinutes.value = (selectedDurationMin % 60).coerceIn(0, 59)
        npMinutes.wrapSelectorWheel = true

        fun updatePreview() {
            val total = (npHours.value * 60 + npMinutes.value).coerceAtLeast(1)
            val fin = FocusScoring.formatFinishTimeFromNow(total * 60)
            tvPreview.text = "${FocusScoring.formatArabicDurationLabel(total)}  ·  ينتهي $fin"
        }
        npHours.setOnValueChangedListener { _, _, _ -> updatePreview() }
        npMinutes.setOnValueChangedListener { _, _, _ -> updatePreview() }
        updatePreview()

        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        view.findViewById<View>(R.id.btnCustomCancel).setOnClickListener { dialog.dismiss() }
        view.findViewById<View>(R.id.btnCustomConfirm).setOnClickListener {
            val total = (npHours.value * 60 + npMinutes.value).coerceIn(1, 720)
            applySelectedDuration(total)
            dialog.dismiss()
        }
        dialog.show()
    }

    // ── TAB 2: Daily Study Plan & Offline Quran Wird ──
    private fun setupPlanTab() {
        b.btnAddTask.setOnClickListener {
            val title = b.etNewTaskTitle.text.toString().trim()
            val min = b.etNewTaskMin.text.toString().toIntOrNull()?.coerceIn(5, 360) ?: 45
            if (title.isEmpty()) {
                Toast.makeText(this, "اكتب اسم المهمة أولاً", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            prefs.addDailyTask(title = title, subject = "", durationMinutes = min)
            b.etNewTaskTitle.setText("")
            refreshPlanTab()
        }

        b.btnHifzMinus.setOnClickListener {
            prefs.quranHifzPage = (prefs.quranHifzPage - 1).coerceAtLeast(1)
            refreshQuranUI()
        }
        b.btnHifzPlus.setOnClickListener {
            prefs.quranHifzPage = (prefs.quranHifzPage + 1).coerceAtMost(604)
            refreshQuranUI()
        }
        b.btnHifzDone.setOnClickListener {
            prefs.quranHifzDoneDate = LocalDate.now().toString()
            prefs.quranHifzPage = (prefs.quranHifzPage + 1).coerceAtMost(604)
            refreshQuranUI()
            Toast.makeText(this, "تقبّل الله! تم تسجيل حفظ اليوم ✨", Toast.LENGTH_SHORT).show()
        }

        b.btnRevMinus.setOnClickListener {
            prefs.quranReviewPage = (prefs.quranReviewPage - 1).coerceAtLeast(1)
            refreshQuranUI()
        }
        b.btnRevPlus.setOnClickListener {
            prefs.quranReviewPage = (prefs.quranReviewPage + 1).coerceAtMost(604)
            refreshQuranUI()
        }
        b.btnRevDone.setOnClickListener {
            prefs.quranRevDoneDate = LocalDate.now().toString()
            prefs.quranReviewPage = (prefs.quranReviewPage + 1).coerceAtMost(604)
            refreshQuranUI()
            Toast.makeText(this, "أحسنت! تم تسجيل المراجعة ✨", Toast.LENGTH_SHORT).show()
        }
        refreshPlanTab()
    }

    private fun refreshPlanTab() {
        val tasks = prefs.getDailyTasks()
        val doneCount = tasks.count { it.done }
        val pct = if (tasks.isEmpty()) 0 else (doneCount * 100) / tasks.size
        b.pbPlanProgress.progress = pct
        b.tvPlanProgressBadge.text = "$pct% ($doneCount/${tasks.size})"

        val nextTask = tasks.firstOrNull { !it.done }
        if (nextTask != null) {
            b.tvPriorityTitle.text = "${nextTask.title} · ${nextTask.durationMinutes} د"
            b.btnStartPriorityTask.visibility = View.VISIBLE
            b.btnStartPriorityTask.setOnClickListener {
                b.etSubject.setText(nextTask.title)
                applySelectedDuration(nextTask.durationMinutes)
                selectTab(TAB_SESSION)
            }
        } else {
            b.tvPriorityTitle.text = "🎉 كل مهام اليوم مكتملة! أضف مهمة جديدة أو ابدأ جلسة مراجعة."
            b.btnStartPriorityTask.visibility = View.GONE
        }

        b.llDailyTasks.removeAllViews()
        tasks.forEach { t ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_stat_tile)
                setPadding(dp(10), dp(9), dp(10), dp(9))
            }
            val check = TextView(this).apply {
                text = if (t.done) "✅" else "⬜"
                textSize = 15f
                setPadding(0, 0, dp(8), 0)
                setOnClickListener {
                    prefs.toggleDailyTask(t.id)
                    refreshPlanTab()
                }
            }
            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setOnClickListener {
                    prefs.toggleDailyTask(t.id)
                    refreshPlanTab()
                }
            }
            val titleTv = TextView(this).apply {
                text = t.title
                textSize = 12.5f
                setTextColor(
                    ContextCompat.getColor(
                        this@MainActivity,
                        if (t.done) R.color.text_3 else R.color.text_1
                    )
                )
            }
            val metaTv = TextView(this).apply {
                text = "${t.durationMinutes} دقيقة"
                textSize = 10.5f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_3))
            }
            textCol.addView(titleTv)
            textCol.addView(metaTv)

            val startBtn = TextView(this).apply {
                text = "▶"
                textSize = 13f
                setTextColor(currentMood.accent)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                setOnClickListener {
                    b.etSubject.setText(t.title)
                    applySelectedDuration(t.durationMinutes)
                    selectTab(TAB_SESSION)
                }
            }
            val delBtn = TextView(this).apply {
                text = "✕"
                textSize = 12.5f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.danger))
                setPadding(dp(6), dp(4), dp(6), dp(4))
                setOnClickListener {
                    prefs.deleteDailyTask(t.id)
                    refreshPlanTab()
                }
            }

            row.addView(check)
            row.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(startBtn)
            row.addView(delBtn)

            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(7) }
            b.llDailyTasks.addView(row, lp)
        }
        refreshQuranUI()
    }

    private fun refreshQuranUI() {
        val today = LocalDate.now().toString()
        val hDone = prefs.quranHifzDoneDate == today
        val rDone = prefs.quranRevDoneDate == today
        b.tvQuranHifzPage.text = "صفحة ${prefs.quranHifzPage} من 604" + if (hDone) " · أُنجز اليوم ✓" else ""
        b.tvQuranRevPage.text = "صفحة ${prefs.quranReviewPage} من 604" + if (rDone) " · أُنجز اليوم ✓" else ""
    }

    private fun onStartLockClicked() {
        if (!hasUsageStatsPermission()) {
            Toast.makeText(this, getString(R.string.missing_usage_perm), Toast.LENGTH_LONG).show()
            selectTab(TAB_STATS)
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, getString(R.string.missing_overlay_perm), Toast.LENGTH_LONG).show()
            selectTab(TAB_STATS)
            return
        }
        val chosen = prefs.selectedPackages.toList()
        if (chosen.isEmpty()) {
            Toast.makeText(this, getString(R.string.select_one_app), Toast.LENGTH_SHORT).show()
            selectTab(TAB_APPS)
            return
        }

        val strict = b.swStrictMode.isChecked
        val subject = b.etSubject.text.toString().trim()
        val durMin = selectedDurationMin.coerceIn(1, 720)
        prefs.lastSubject = subject
        prefs.lastDurationMinutes = durMin

        if (strict) {
            val missing = mutableListOf<String>()
            if (!isAccessibilityEnabled()) missing.add("• الحماية الفورية (إمكانية الوصول)")
            if (!isDeviceAdminEnabled()) missing.add("• منع حذف التطبيق (مدير الجهاز)")
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) missing.add("• استثناء تحسين البطارية (لثبات القفل بعد إعادة التشغيل)")

            if (missing.isNotEmpty()) {
                AlertDialog.Builder(this)
                    .setTitle("🛡️ تفعيل الحماية الفولاذية الكاملة")
                    .setMessage(
                        "لأقوى قفل ممكن وحتى لا يفصل أبداً بعد إعادة التشغيل، يُنصح بتفعيل:\n\n" +
                            missing.joinToString("\n")
                    )
                    .setPositiveButton("تفعيلها الآن") { _, _ -> selectTab(TAB_STATS) }
                    .setNegativeButton("ابدأ الآن") { _, _ ->
                        launchLockService(chosen, subject, durMin, strict)
                    }
                    .show()
                return
            }
        }

        launchLockService(chosen, subject, durMin, strict)
    }

    private fun launchLockService(chosen: List<String>, subject: String, durMin: Int, strict: Boolean) {
        val startIntent = Intent(this, FocusLockService::class.java).apply {
            action = FocusLockService.ACTION_START
            putStringArrayListExtra(FocusLockService.EXTRA_ALLOWED_PACKAGES, ArrayList(chosen))
            putExtra(FocusLockService.EXTRA_SUBJECT, subject)
            putExtra(FocusLockService.EXTRA_DURATION_MIN, durMin)
            putExtra(FocusLockService.EXTRA_STRICT_MODE, strict)
        }
        ContextCompat.startForegroundService(this, startIntent)
    }

    private fun renderProfiles() {
        val list = prefs.getProfiles()
        b.llProfiles.removeAllViews()
        b.tvProfilesEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        list.forEach { p ->
            val chip = TextView(this).apply {
                text = "${p.name} · ${FocusScoring.formatCompactDuration(p.durationMinutes)}"
                setBackgroundResource(R.drawable.bg_chip)
                setTextColor(currentMood.accent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setPadding(dp(12), dp(7), dp(12), dp(7))
                setOnClickListener {
                    b.etSubject.setText(p.subject)
                    applySelectedDuration(p.durationMinutes)
                    val set = p.packages.toSet()
                    prefs.selectedPackages = set
                    if (::adapter.isInitialized) adapter.setSelectedPackages(set)
                    updateAppsSummaryCount()
                    Toast.makeText(this@MainActivity, "تم تطبيق «${p.name}»", Toast.LENGTH_SHORT).show()
                }
                setOnLongClickListener {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("حذف الوضع «${p.name}»؟")
                        .setPositiveButton("حذف") { _, _ ->
                            prefs.deleteProfile(p.name)
                            renderProfiles()
                        }
                        .setNegativeButton("إلغاء", null)
                        .show()
                    true
                }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(8)
            }
            b.llProfiles.addView(chip, lp)
        }
    }

    // ── TAB 3: WebAPK-Smart Apps Picker & Hidden Floating Edge Handle ──
    private fun setupAppsAndStealthTab() {
        b.swStealthEnabled.isChecked = prefs.stealthEnabled
        b.swStealthEnabled.setOnCheckedChangeListener { _, checked ->
            prefs.stealthEnabled = checked
            notifyServiceStealthChanged()
        }

        if (prefs.stealthEdge == "left") b.rbEdgeLeft.isChecked = true else b.rbEdgeRight.isChecked = true
        b.rgEdge.setOnCheckedChangeListener { _, checkedId ->
            prefs.stealthEdge = if (checkedId == R.id.rbEdgeLeft) "left" else "right"
            notifyServiceStealthChanged()
        }

        val currentOp = prefs.stealthOpacityPercent.coerceIn(0, 80)
        b.sbStealthOpacity.max = 80
        b.sbStealthOpacity.progress = currentOp
        b.tvOpacityVal.text = if (currentOp == 0) "0% (مخفي تماماً)" else "$currentOp%"
        b.sbStealthOpacity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val pct = progress.coerceIn(0, 80)
                b.tvOpacityVal.text = if (pct == 0) "0% (مخفي تماماً)" else "$pct%"
                prefs.stealthOpacityPercent = pct
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                notifyServiceStealthChanged()
            }
        })

        b.btnPreviewStealth.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, getString(R.string.missing_overlay_perm), Toast.LENGTH_LONG).show()
                selectTab(TAB_STATS)
                return@setOnClickListener
            }
            val action = if (FocusLockService.isRunning) {
                FocusLockService.ACTION_UPDATE_STEALTH
            } else {
                FocusLockService.ACTION_PREVIEW_STEALTH
            }
            startService(Intent(this, FocusLockService::class.java).apply { this.action = action })
        }

        adapter = AppListAdapter(
            onToggle = { pkg, checked ->
                if (prefs.hasUnexpiredActiveSession()) return@AppListAdapter
                val next = prefs.selectedPackages.toMutableSet()
                if (checked) next.add(pkg) else next.remove(pkg)
                prefs.selectedPackages = next
                updateAppsSummaryCount()
            },
            onFilteredCountChanged = { count ->
                val loading = b.pbLoadingApps.visibility == View.VISIBLE
                b.tvNoApps.visibility = if (!loading && count == 0) View.VISIBLE else View.GONE
            }
        )
        b.rvApps.layoutManager = LinearLayoutManager(this)
        b.rvApps.adapter = adapter

        b.btnFilterSelected.setOnClickListener {
            selectedOnlyFilter = !selectedOnlyFilter
            adapter.setSelectedOnly(selectedOnlyFilter)
            b.btnFilterSelected.strokeColor = ColorStateList.valueOf(
                if (selectedOnlyFilter) currentMood.accent else ContextCompat.getColor(this, R.color.border_1)
            )
            b.btnFilterSelected.setTextColor(
                if (selectedOnlyFilter) currentMood.accent else ContextCompat.getColor(this, R.color.text_2)
            )
        }

        b.btnClearSelected.setOnClickListener {
            if (prefs.hasUnexpiredActiveSession()) return@setOnClickListener
            prefs.selectedPackages = emptySet()
            adapter.setSelectedPackages(emptySet())
            updateAppsSummaryCount()
        }

        b.etSearchApps.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                adapter.applyFilter(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        // Async loading prevents UI lag on phones with many apps & WebAPKs
        b.pbLoadingApps.visibility = View.VISIBLE
        b.rvApps.visibility = View.GONE
        b.tvNoApps.visibility = View.GONE
        bgExecutor.execute {
            val installed = loadLaunchableAppsAndWebApps()
            val savedSelected = prefs.selectedPackages
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                b.pbLoadingApps.visibility = View.GONE
                b.rvApps.visibility = View.VISIBLE
                adapter.submit(installed, savedSelected)
                updateAppsSummaryCount()
            }
        }
    }

    private fun updateAppsSummaryCount() {
        val selectedList = prefs.selectedPackages.toList()
        val cnt = selectedList.size
        val expanded = PackageGuardHelper.expandAllowedPackages(this, selectedList)
        val linkedCnt = expanded.linkedBrowserPackages.size
        b.tvSelectedCount.text = "$cnt محدد"
        b.tvFocusAppsSummary.text = when {
            cnt > 0 && linkedCnt > 0 -> "تم اختيار $cnt تطبيق · ربط تلقائي مع $linkedCnt متصفح للمنصات"
            cnt > 0 -> "تم اختيار $cnt تطبيق مسموح · اضغط للتعديل أو ضبط الزر العائم"
            else -> "لم يتم اختيار أي تطبيق بعد — اضغط للاختيار"
        }
    }

    private fun notifyServiceStealthChanged() {
        if (!FocusLockService.isRunning && !FocusLockService.isPreviewing) return
        try {
            startService(Intent(this, FocusLockService::class.java).apply {
                action = FocusLockService.ACTION_UPDATE_STEALTH
            })
        } catch (_: Exception) {
        }
    }

    /** Loads BOTH standard launcher apps AND installed educational platform WebAPKs/PWAs with browser-link badges. */
    @Suppress("DEPRECATION")
    private fun loadLaunchableAppsAndWebApps(): List<AppEntry> {
        val seen = LinkedHashMap<String, AppEntry>()
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = try {
            packageManager.queryIntentActivities(intent, 0)
        } catch (_: Exception) {
            emptyList()
        }
        resolved.forEach { ri ->
            try {
                val pkg = ri.activityInfo.packageName
                if (pkg == packageName || seen.containsKey(pkg)) return@forEach
                val label = try {
                    ri.loadLabel(packageManager).toString()
                } catch (_: Exception) {
                    pkg
                }
                val icon = try {
                    ri.loadIcon(packageManager)
                } catch (_: Exception) {
                    null
                }
                val webInfo = PackageGuardHelper.inspectWebApp(this, pkg)
                val badge = if (webInfo.isWebApp) {
                    if (!webInfo.hostBrowserLabel.isNullOrBlank()) {
                        "منصة ويب · مترابطة تلقائياً مع ${webInfo.hostBrowserLabel}"
                    } else {
                        "منصة ويب · مترابطة تلقائياً"
                    }
                } else null
                seen[pkg] = AppEntry(
                    packageName = pkg,
                    label = label,
                    icon = icon,
                    isWebApp = webInfo.isWebApp,
                    badgeLabel = badge
                )
            } catch (_: Exception) {
            }
        }

        // Also scan installed WebAPK packages that some OEM launchers omit from CATEGORY_LAUNCHER queries
        try {
            val installedApps = packageManager.getInstalledApplications(PackageManager.GET_META_DATA)
            for (ai in installedApps) {
                val pkg = ai.packageName
                if (pkg == packageName || seen.containsKey(pkg)) continue
                val webInfo = PackageGuardHelper.inspectWebApp(this, pkg)
                if (!webInfo.isWebApp) continue
                val label = try {
                    packageManager.getApplicationLabel(ai).toString()
                } catch (_: Exception) {
                    pkg
                }
                val icon = try {
                    packageManager.getApplicationIcon(ai)
                } catch (_: Exception) {
                    null
                }
                val badge = if (!webInfo.hostBrowserLabel.isNullOrBlank()) {
                    "منصة ويب · مترابطة تلقائياً مع ${webInfo.hostBrowserLabel}"
                } else {
                    "منصة ويب · مترابطة تلقائياً"
                }
                seen[pkg] = AppEntry(
                    packageName = pkg,
                    label = label,
                    icon = icon,
                    isWebApp = true,
                    badgeLabel = badge
                )
            }
        } catch (_: Exception) {
        }

        return seen.values.sortedWith(
            compareByDescending<AppEntry> { it.isWebApp }
                .thenBy { it.label.lowercase() }
        )
    }

    // ── TAB 4: Rank Ladder, Pulse Bars, Heatmap, Goals, Student Name & 6-Step Shield ──
    @SuppressLint("BatteryLife")
    private fun setupStatsAndPermissionsTab() {
        b.btnPermAccessibility.setOnClickListener {
            startSafeActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        b.btnPermUsage.setOnClickListener {
            startSafeActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        b.btnPermOverlay.setOnClickListener {
            startSafeActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        b.btnPermDeviceAdmin.setOnClickListener {
            val admin = ComponentName(this, FocusDeviceAdminReceiver::class.java)
            val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin)
                putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    "لمنع إلغاء تثبيت تطبيق معسكر التركيز أثناء الجلسات الصارمة."
                )
            }
            startSafeActivity(intent)
        }
        b.btnPermNotif.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                try {
                    notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } catch (_: Exception) {
                    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    }
                    startSafeActivity(intent)
                }
            }
        }
        b.btnPermBattery.setOnClickListener {
            try {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                )
            } catch (_: Exception) {
                startSafeActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
        b.btnOemAutostart.setOnClickListener { openOemAutostartSettings() }

        b.swSoundEnabled.isChecked = prefs.soundEnabled
        b.swSoundEnabled.setOnCheckedChangeListener { _, checked -> prefs.soundEnabled = checked }

        b.btnRecentSessions.setOnClickListener { showRecentSessionsDialog() }
        b.btnClearHistory.setOnClickListener {
            if (prefs.hasUnexpiredActiveSession()) {
                Toast.makeText(this, "لا يمكن مسح السجل أثناء جلسة نشطة", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            AlertDialog.Builder(this)
                .setTitle("مسح سجل الجلسات؟")
                .setMessage("سيتم حذف كل الجلسات المحفوظة وإعادة السلسلة للصفر.")
                .setPositiveButton("مسح") { _, _ ->
                    prefs.clearAllSessions()
                    refreshStatsAndHeatmap()
                    refreshGoalsUI()
                }
                .setNegativeButton("إلغاء", null)
                .show()
        }

        b.etDailyGoalMin.setText(prefs.dailyGoalMinutes.toString())
        b.etWeeklyGoalHours.setText(prefs.weeklyGoalHours.toString())
        b.btnSaveWeeklyGoal.setOnClickListener {
            val dMin = b.etDailyGoalMin.text.toString().toIntOrNull()?.coerceIn(15, 900) ?: 180
            val wHrs = b.etWeeklyGoalHours.text.toString().toIntOrNull()?.coerceIn(1, 168) ?: 15
            prefs.dailyGoalMinutes = dMin
            prefs.weeklyGoalHours = wHrs
            b.etDailyGoalMin.setText(dMin.toString())
            b.etWeeklyGoalHours.setText(wHrs.toString())
            refreshGoalsUI()
            updateTimelineForecast()
            Toast.makeText(this, "تم حفظ الأهداف بنجاح", Toast.LENGTH_SHORT).show()
        }

        b.etStudentName.setText(prefs.studentName)
        b.btnSaveName.setOnClickListener {
            prefs.studentName = b.etStudentName.text.toString().trim()
            updateLiveClockAndGreeting()
            Toast.makeText(this, "تم حفظ الاسم ✨", Toast.LENGTH_SHORT).show()
        }

        refreshPermissionUI()
        refreshStatsAndHeatmap()
        refreshGoalsUI()
    }

    private fun startSafeActivity(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "تعذر فتح شاشة الإعدادات على هذا الجهاز", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openOemAutostartSettings() {
        val candidates = listOf(
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
            ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity")
        )
        for (cn in candidates) {
            try {
                val i = Intent().setComponent(cn).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (packageManager.resolveActivity(i, 0) != null) {
                    startActivity(i)
                    Toast.makeText(this, "اسمح بـ «التشغيل التلقائي» لمعسكر التركيز لثبات القفل بعد إعادة التشغيل", Toast.LENGTH_LONG).show()
                    return
                }
            } catch (_: Exception) {
            }
        }
        startSafeActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
            }
        )
        Toast.makeText(this, "اضبط البطارية على «غير مقيد / Unrestricted» لثبات القفل بعد إعادة التشغيل", Toast.LENGTH_LONG).show()
    }

    private fun refreshPermissionUI() {
        val hasAcc = isAccessibilityEnabled()
        val hasUsage = hasUsageStatsPermission()
        val hasOverlay = Settings.canDrawOverlays(this)
        val hasAdmin = isDeviceAdminEnabled()
        val hasNotif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else true
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val ignoringBat = pm.isIgnoringBatteryOptimizations(packageName)

        b.btnPermAccessibility.text = if (hasAcc) getString(R.string.granted) else getString(R.string.grant_btn)
        b.btnPermAccessibility.isEnabled = !hasAcc
        b.btnPermUsage.text = if (hasUsage) getString(R.string.granted) else getString(R.string.grant_btn)
        b.btnPermUsage.isEnabled = !hasUsage
        b.btnPermOverlay.text = if (hasOverlay) getString(R.string.granted) else getString(R.string.grant_btn)
        b.btnPermOverlay.isEnabled = !hasOverlay
        b.btnPermDeviceAdmin.text = if (hasAdmin) getString(R.string.granted) else getString(R.string.grant_btn)
        b.btnPermDeviceAdmin.isEnabled = !hasAdmin
        b.btnPermNotif.text = if (hasNotif) getString(R.string.granted) else getString(R.string.grant_btn)
        b.btnPermNotif.isEnabled = !hasNotif
        b.btnPermBattery.text = if (ignoringBat) getString(R.string.granted) else getString(R.string.grant_btn)
        b.btnPermBattery.isEnabled = !ignoringBat

        val readyCount = listOf(hasAcc, hasUsage, hasOverlay, hasAdmin, hasNotif, ignoringBat).count { it }
        if (readyCount == 6) {
            b.tvProtectionSummary.text = "🛡️ درع الحماية الفولاذي مفعّل (6/6)"
            b.tvProtectionSummary.setTextColor(ContextCompat.getColor(this, R.color.success))
            b.btnFixPermissions.visibility = View.GONE
        } else {
            b.tvProtectionSummary.text = "⚠️ قوة القفل: $readyCount من 6 — فعّل الباقي لحظر فولاذي"
            b.tvProtectionSummary.setTextColor(ContextCompat.getColor(this, R.color.warning))
            b.btnFixPermissions.visibility = View.VISIBLE
        }
    }

    private fun isDeviceAdminEnabled(): Boolean {
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        return dpm.isAdminActive(ComponentName(this, FocusDeviceAdminReceiver::class.java))
    }

    private fun isAccessibilityEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        val expected = ComponentName(this, FocusAccessibilityService::class.java).flattenToString()
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabled)
        while (splitter.hasNext()) {
            val svc = splitter.next()
            if (svc.equals(expected, ignoreCase = true)) return true
        }
        return false
    }

    private fun hasUsageStatsPermission(): Boolean {
        val appOps = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun refreshStatsAndHeatmap() {
        val st = prefs.getStatsSummary()
        todayMinutesCache = st.todayMinutes
        b.tvStatToday.text = "${st.todayMinutes} د"
        b.tvStatStreak.text = "${st.streakDays} يوم"
        b.tvStatSessions.text = "${st.totalSessions}"
        b.tvStatHours.text = "${st.totalHours} س"

        // Rank Ladder Ring
        val rank = FocusRankLadder.compute(st.totalHours)
        b.rankRing.setState(rank.pct, rank.emoji, currentMood)
        b.tvRankTitle.text = rank.title
        b.tvRankSub.text = "القادمة: ${rank.nextTitle} · ${st.totalHours} / ${rank.targetHours} س"

        // 7-Day Pulse Equalizer
        b.pulseBars.setData(prefs.getLast7DaysPulse(), currentMood)

        // 30-Day Heatmap
        val cells = prefs.getCalendarHeatmap(30)
        b.glHeatmap.removeAllViews()
        val palette = if (prefs.darkTheme) {
            intArrayOf(
                currentMood.borderColor,
                Color.parseColor("#3B337A"),
                currentMood.accent,
                currentMood.accent2,
                currentMood.dialGlow
            )
        } else {
            intArrayOf(
                Color.parseColor("#E6E2F5"),
                Color.parseColor("#C7BDF4"),
                Color.parseColor("#9A8AE9"),
                currentMood.accent,
                currentMood.accent2
            )
        }
        val sizePx = dp(22)
        val marginPx = dp(3)
        val cornerPx = dp(6).toFloat()
        cells.forEach { cell ->
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = cornerPx
                setColor(palette[cell.intensity.coerceIn(0, 4)])
            }
            val v = View(this).apply {
                background = bg
                contentDescription = "${cell.date}: ${cell.seconds / 60} د"
                setOnClickListener {
                    Toast.makeText(
                        this@MainActivity,
                        "${cell.date} · ${cell.seconds / 60} دقيقة",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            val lp = GridLayout.LayoutParams().apply {
                width = 0
                height = sizePx
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(marginPx, marginPx, marginPx, marginPx)
            }
            b.glHeatmap.addView(v, lp)
        }
    }

    private fun refreshGoalsUI() {
        val dg = prefs.getDailyGoalProgress()
        b.pbDailyGoal.progress = dg.pct
        b.tvDailyPct.text = "${dg.pct}%"
        b.tvDailySummary.text = "اليوم: ${dg.studiedMinutes} د من ${dg.goalMinutes} د"

        val wg = prefs.getWeeklyGoalProgress()
        b.pbWeeklyGoal.progress = wg.pct
        b.tvWeeklyPct.text = "${wg.pct}%"
        b.tvWeeklySummary.text = "الأسبوع: ${wg.studiedHours} س من ${wg.goalHours} س (${wg.sessionsCount} جلسة)"
    }

    private fun showRecentSessionsDialog() {
        val list = prefs.getRecentSessions(15)
        if (list.isEmpty()) {
            Toast.makeText(this, "لا توجد جلسات مسجلة بعد", Toast.LENGTH_SHORT).show()
            return
        }
        val lines = list.map { s ->
            val subj = s.subject.ifBlank { "مذاكرة عامة" }
            "${s.date} · $subj · ${FocusScoring.formatClock(s.durationSeconds)} · ${s.focusScore}/100"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("آخر الجلسات")
            .setItems(lines, null)
            .setPositiveButton("إغلاق", null)
            .show()
    }

    private fun syncActiveSessionUI() {
        val saved = prefs.getActiveSession()
        val active = FocusLockService.isRunning || (saved != null && prefs.computeSafeRemainingMs(saved) > 1000L)

        b.activeLockView.visibility = if (active) View.VISIBLE else View.GONE
        b.setupFocusView.visibility = if (active) View.GONE else View.VISIBLE

        b.tvAppsLockedBanner.visibility = if (active) View.VISIBLE else View.GONE
        b.cardAppPicker.visibility = if (active) View.GONE else View.VISIBLE

        if (active) {
            val remSec = if (FocusLockService.isRunning) {
                FocusLockService.remainingSeconds
            } else {
                ((saved?.let { prefs.computeSafeRemainingMs(it) } ?: 0L) / 1000L).toInt()
            }
            val totalSec = (if (FocusLockService.isRunning) FocusLockService.activeTotalSeconds else saved?.totalSeconds ?: 1).coerceAtLeast(1)
            val drifts = if (FocusLockService.isRunning) FocusLockService.currentDrifts else saved?.driftCount ?: 0
            val strict = if (FocusLockService.isRunning) FocusLockService.activeStrictMode else saved?.strictMode ?: true
            val subj = (if (FocusLockService.isRunning) FocusLockService.activeSubject else saved?.subject.orEmpty()).ifBlank { "مذاكرة عامة" }
            val pkgs = saved?.allowedPackages ?: emptyList()

            b.dialActive.setActiveCountdown(remSec, totalSec, subj)
            b.tvActiveMeta.text = "مسموح: ${pkgs.size} تطبيق · محاولات الخروج: $drifts"
            b.tvActiveStrictNote.visibility = if (strict) View.VISIBLE else View.GONE
            b.btnStopNonStrict.visibility = if (strict) View.GONE else View.VISIBLE
            b.tvHeaderSub.text = "قفل فولاذي نشط · متبقي ${FocusScoring.formatClock(remSec)}"

            if (pkgs != lastRenderedAllowedList) {
                lastRenderedAllowedList = pkgs
                b.llActiveAllowedApps.removeAllViews()
                pkgs.forEach { pkg ->
                    val webInfo = PackageGuardHelper.inspectWebApp(this, pkg)
                    val label = PackageGuardHelper.resolveAppLabel(packageManager, pkg)
                    val suffix = if (webInfo.isWebApp) " (منصة ويب)" else ""
                    val row = TextView(this).apply {
                        text = "↗  $label$suffix"
                        setBackgroundResource(R.drawable.bg_stat_tile)
                        setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_1))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                        setPadding(dp(14), dp(12), dp(14), dp(12))
                        setOnClickListener {
                            PackageGuardHelper.launchPackageSmart(this@MainActivity, pkg, pkgs)
                        }
                    }
                    val lp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                    b.llActiveAllowedApps.addView(row, lp)
                }
            }
        } else {
            lastRenderedAllowedList = emptyList()
            b.tvHeaderSub.text = getString(R.string.app_subtitle)
        }
    }

    private fun maybeShowLastSummary() {
        val rec = prefs.getLastSession() ?: return
        prefs.clearLastSummary()
        val bd = FocusScoring.computeBreakdown(rec.durationSeconds, rec.driftCount)
        val msg = buildString {
            appendLine("جودة التركيز: ${bd.finalScore}/100 (${bd.gradeLabel})")
            appendLine("المدة: ${FocusScoring.formatClock(rec.durationSeconds)}")
            appendLine("محاولات الخروج: ${bd.driftCount} (−${bd.driftPenalty.toInt()} نقطة)")
            if (rec.subject.isNotBlank()) appendLine("المادة: ${rec.subject}")
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.summary_title))
            .setMessage(msg.trim())
            .setPositiveButton(getString(R.string.summary_ok), null)
            .show()
        refreshStatsAndHeatmap()
        refreshGoalsUI()
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    companion object {
        private const val TAB_SESSION = 0
        private const val TAB_PLAN = 1
        private const val TAB_APPS = 2
        private const val TAB_STATS = 3
    }
}
