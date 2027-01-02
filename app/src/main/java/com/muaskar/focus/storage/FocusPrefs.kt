package com.muaskar.focus.storage

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.muaskar.focus.model.ActiveSessionState
import com.muaskar.focus.model.DailyGoalProgress
import com.muaskar.focus.model.DailyTask
import com.muaskar.focus.model.DayPulse
import com.muaskar.focus.model.FocusProfile
import com.muaskar.focus.model.HeatmapCell
import com.muaskar.focus.model.SessionRecord
import com.muaskar.focus.model.StatsSummary
import com.muaskar.focus.model.WeeklyGoalProgress
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import kotlin.math.min
import kotlin.math.roundToInt

class FocusPrefs(context: Context) {
    private val appCtx = context.applicationContext
    // Use device-protected storage so BootReceiver & Direct Boot services can read active lock BEFORE first unlock!
    private val storageCtx: Context = try {
        appCtx.createDeviceProtectedStorageContext()
    } catch (_: Exception) {
        appCtx
    }
    private val prefs = storageCtx.getSharedPreferences("muaskar_focus_prefs", Context.MODE_PRIVATE)

    var selectedPackages: Set<String>
        get() = prefs.getStringSet(KEY_SELECTED_PKGS, emptySet())?.toSet() ?: emptySet()
        set(value) = prefs.edit().putStringSet(KEY_SELECTED_PKGS, value.toSet()).apply()

    var lastSubject: String
        get() = prefs.getString(KEY_SUBJECT, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SUBJECT, value.trim().take(60)).apply()

    var lastDurationMinutes: Int
        get() = prefs.getInt(KEY_DURATION_MIN, 45).coerceIn(1, 720)
        set(value) = prefs.edit().putInt(KEY_DURATION_MIN, value.coerceIn(1, 720)).apply()

    var strictModeDefault: Boolean
        get() = prefs.getBoolean(KEY_STRICT_MODE, true)
        set(value) = prefs.edit().putBoolean(KEY_STRICT_MODE, value).apply()

    var dailyGoalMinutes: Int
        get() = prefs.getInt(KEY_DAILY_GOAL_MIN, 180).coerceIn(15, 900)
        set(value) = prefs.edit().putInt(KEY_DAILY_GOAL_MIN, value.coerceIn(15, 900)).apply()

    var weeklyGoalHours: Int
        get() = prefs.getInt(KEY_WEEKLY_GOAL_HOURS, 15).coerceIn(1, 168)
        set(value) = prefs.edit().putInt(KEY_WEEKLY_GOAL_HOURS, value.coerceIn(1, 168)).apply()

    var darkTheme: Boolean
        get() = prefs.getBoolean(KEY_DARK_THEME, true)
        set(value) = prefs.edit().putBoolean(KEY_DARK_THEME, value).apply()

    var soundEnabled: Boolean
        get() = prefs.getBoolean(KEY_SOUND_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_SOUND_ENABLED, value).apply()

    var stealthEnabled: Boolean
        get() = prefs.getBoolean(KEY_STEALTH_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_STEALTH_ENABLED, value).apply()

    var stealthEdge: String
        get() = prefs.getString(KEY_STEALTH_EDGE, "right") ?: "right"
        set(value) = prefs.edit().putString(KEY_STEALTH_EDGE, if (value == "left") "left" else "right").apply()

    var hasSeenWelcome: Boolean
        get() = prefs.getBoolean(KEY_HAS_SEEN_WELCOME, false)
        set(value) = prefs.edit().putBoolean(KEY_HAS_SEEN_WELCOME, value).apply()

    /** 0..80 percent (0% = completely invisible bezel hot-zone!) */
    var stealthOpacityPercent: Int
        get() = prefs.getInt(KEY_STEALTH_OPACITY, 14).coerceIn(0, 80)
        set(value) = prefs.edit().putInt(KEY_STEALTH_OPACITY, value.coerceIn(0, 80)).apply()

    var stealthYFraction: Float
        get() = prefs.getFloat(KEY_STEALTH_Y_FRAC, 0.42f).coerceIn(0.08f, 0.85f)
        set(value) = prefs.edit().putFloat(KEY_STEALTH_Y_FRAC, value.coerceIn(0.08f, 0.85f)).apply()

    /** V6 Mood Themes: nebula | aurora | ember | crystal */
    var moodTheme: String
        get() = prefs.getString(KEY_MOOD_THEME, "nebula") ?: "nebula"
        set(value) {
            val safe = when (value) {
                "aurora", "ember", "crystal" -> value
                else -> "nebula"
            }
            prefs.edit().putString(KEY_MOOD_THEME, safe).apply()
        }

    var studentName: String
        get() = prefs.getString(KEY_STUDENT_NAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_STUDENT_NAME, value.trim().take(28)).apply()

    /** Ambient Soundscape: off | rain | brown | waves | drone */
    var soundKind: String
        get() = prefs.getString(KEY_SOUND_KIND, "off") ?: "off"
        set(value) = prefs.edit().putString(KEY_SOUND_KIND, value).apply()

    var soundVolume: Int
        get() = prefs.getInt(KEY_SOUND_VOLUME, 55).coerceIn(0, 100)
        set(value) = prefs.edit().putInt(KEY_SOUND_VOLUME, value.coerceIn(0, 100)).apply()

    /** Offline Quran Wird (Madinah Mushaf defaults matching desktop plan starting page 233). */
    var quranHifzPage: Int
        get() = prefs.getInt(KEY_QURAN_HIFZ_PAGE, 233).coerceIn(1, 604)
        set(value) = prefs.edit().putInt(KEY_QURAN_HIFZ_PAGE, value.coerceIn(1, 604)).apply()

    var quranReviewPage: Int
        get() = prefs.getInt(KEY_QURAN_REV_PAGE, 16).coerceIn(1, 604)
        set(value) = prefs.edit().putInt(KEY_QURAN_REV_PAGE, value.coerceIn(1, 604)).apply()

    var quranHifzDoneDate: String
        get() = prefs.getString(KEY_QURAN_HIFZ_DONE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_QURAN_HIFZ_DONE, value).apply()

    var quranRevDoneDate: String
        get() = prefs.getString(KEY_QURAN_REV_DONE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_QURAN_REV_DONE, value).apply()

    fun getCurrentBootCount(): Int {
        return try {
            Settings.Global.getInt(appCtx.contentResolver, Settings.Global.BOOT_COUNT, -1)
        } catch (_: Exception) {
            -1
        }
    }

    // ── Persistent Active Strict Session (survives reboot, clock tampering & force-stop) ──
    @Synchronized
    fun saveActiveSession(state: ActiveSessionState) {
        val pkgs = JSONArray()
        state.allowedPackages.forEach { pkgs.put(it) }
        val linkedArr = JSONArray()
        state.linkedPackages.forEach { linkedArr.put(it) }
        val o = JSONObject()
            .put("active", state.active)
            .put("subject", state.subject)
            .put("packages", pkgs)
            .put("linked_packages", linkedArr)
            .put("total_seconds", state.totalSeconds)
            .put("start_wall_ms", state.startWallMs)
            .put("end_wall_ms", state.endWallMs)
            .put("remaining_ms_snapshot", state.remainingMsSnapshot.coerceAtLeast(0L))
            .put("last_heartbeat_wall_ms", state.lastHeartbeatWallMs)
            .put("last_elapsed_ms", state.lastElapsedRealtimeMs)
            .put("last_boot_count", state.lastBootCount)
            .put("drift_count", state.driftCount.coerceAtLeast(0))
            .put("last_allowed_idx", state.lastAllowedIndex.coerceAtLeast(0))
            .put("strict_mode", state.strictMode)
        // Use commit() for synchronous flush to disk before any reboot/crash/power-off
        prefs.edit().putString(KEY_ACTIVE_SESSION, o.toString()).commit()
        stateVersion++
    }

    fun getActiveSession(): ActiveSessionState? {
        val raw = prefs.getString(KEY_ACTIVE_SESSION, null) ?: return null
        return try {
            val o = JSONObject(raw)
            if (!o.optBoolean("active", false)) return null
            val pkgsArr = o.optJSONArray("packages") ?: JSONArray()
            val pkgs = mutableListOf<String>()
            for (i in 0 until pkgsArr.length()) {
                val p = pkgsArr.optString(i)
                if (p.isNotBlank()) pkgs.add(p)
            }
            val linkedArr = o.optJSONArray("linked_packages") ?: JSONArray()
            val linked = mutableListOf<String>()
            for (i in 0 until linkedArr.length()) {
                val lp = linkedArr.optString(i)
                if (lp.isNotBlank()) linked.add(lp)
            }
            if (pkgs.isEmpty()) return null
            ActiveSessionState(
                active = true,
                subject = o.optString("subject"),
                allowedPackages = pkgs,
                linkedPackages = linked,
                totalSeconds = o.optInt("total_seconds", 2700).coerceAtLeast(10),
                startWallMs = o.optLong("start_wall_ms", 0L),
                endWallMs = o.optLong("end_wall_ms", 0L),
                remainingMsSnapshot = o.optLong("remaining_ms_snapshot", 0L).coerceAtLeast(0L),
                lastHeartbeatWallMs = o.optLong("last_heartbeat_wall_ms", 0L),
                lastElapsedRealtimeMs = o.optLong("last_elapsed_ms", 0L),
                lastBootCount = o.optInt("last_boot_count", -1),
                driftCount = o.optInt("drift_count", 0).coerceAtLeast(0),
                lastAllowedIndex = o.optInt("last_allowed_idx", 0).coerceAtLeast(0),
                strictMode = o.optBoolean("strict_mode", true)
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Ultra-resilient remaining time calculation:
     * 1. Same boot session (verified via BOOT_COUNT and monotonic elapsedRealtime):
     *    100% immune to BOTH forward and backward clock/date/timezone tampering!
     * 2. After a real device reboot (BOOT_COUNT changed OR elapsedRealtime reset):
     *    Uses clamped wall-clock delta while guarding against backward jumps or implausible
     *    early-boot clock resets (e.g., 1970 or huge forward date jump during restart).
     */
    fun computeSafeRemainingMs(state: ActiveSessionState, nowWallMs: Long = System.currentTimeMillis()): Long {
        if (!state.active) return 0L
        val maxMs = state.totalSeconds * 1000L
        val nowElapsed = SystemClock.elapsedRealtime()
        val currentBoot = getCurrentBootCount()

        val sameBootByCount = (state.lastBootCount >= 0 && currentBoot >= 0 && state.lastBootCount == currentBoot)
        val sameBootByElapsed = (state.lastBootCount < 0 && state.lastElapsedRealtimeMs > 0L && nowElapsed >= state.lastElapsedRealtimeMs)

        if ((sameBootByCount || sameBootByElapsed) && state.lastElapsedRealtimeMs > 0L && nowElapsed >= state.lastElapsedRealtimeMs) {
            val realDelta = nowElapsed - state.lastElapsedRealtimeMs
            return (state.remainingMsSnapshot - realDelta).coerceIn(0L, maxMs)
        }

        // Real reboot occurred — carefully deduct realistic offline/reboot elapsed time
        val snap = state.remainingMsSnapshot.coerceIn(0L, maxMs)
        if (state.lastHeartbeatWallMs <= 0L) {
            return (state.endWallMs - nowWallMs).coerceIn(0L, maxMs)
        }
        // Guard against clock being set backward OR reset to pre-2024 epoch on early boot
        if (nowWallMs < state.lastHeartbeatWallMs || nowWallMs < MIN_VALID_WALL_MS) {
            return snap
        }
        val wallDelta = nowWallMs - state.lastHeartbeatWallMs
        // Guard against someone jumping the clock far forward (e.g., +24 hours) during power-off/reboot:
        // a normal reboot takes 20s-2min, never >12h while an active strict session is under 12h.
        val suspiciousJumpLimitMs = (maxMs + 60 * 60 * 1000L).coerceAtMost(12 * 60 * 60 * 1000L)
        if (wallDelta > suspiciousJumpLimitMs && snap > 30_000L) {
            // Deduct only a small conservative reboot penalty (1 minute) instead of letting user skip the whole session!
            return (snap - 60_000L).coerceAtLeast(30_000L)
        }
        return (snap - wallDelta).coerceIn(0L, maxMs)
    }

    /** Re-anchors monotonic counters immediately after reboot so the lock is tamper-proof again. */
    @Synchronized
    fun reanchorAfterBoot(nowWallMs: Long = System.currentTimeMillis()): ActiveSessionState? {
        val cur = getActiveSession() ?: return null
        val safeRem = computeSafeRemainingMs(cur, nowWallMs)
        if (safeRem <= 1000L) return null
        val updated = cur.copy(
            remainingMsSnapshot = safeRem,
            endWallMs = nowWallMs + safeRem,
            lastHeartbeatWallMs = nowWallMs,
            lastElapsedRealtimeMs = SystemClock.elapsedRealtime(),
            lastBootCount = getCurrentBootCount()
        )
        saveActiveSession(updated)
        return updated
    }

    fun hasUnexpiredActiveSession(): Boolean {
        val state = getActiveSession() ?: return false
        return computeSafeRemainingMs(state) > 1000L
    }

    @Synchronized
    fun updateActiveSessionHeartbeat(
        remainingMs: Long,
        driftCount: Int,
        lastAllowedIndex: Int,
        nowWallMs: Long = System.currentTimeMillis()
    ) {
        val cur = getActiveSession() ?: return
        val safeRem = remainingMs.coerceAtLeast(0L)
        saveActiveSession(
            cur.copy(
                remainingMsSnapshot = safeRem,
                endWallMs = nowWallMs + safeRem,
                lastHeartbeatWallMs = nowWallMs,
                lastElapsedRealtimeMs = SystemClock.elapsedRealtime(),
                lastBootCount = getCurrentBootCount(),
                driftCount = driftCount.coerceAtLeast(0),
                lastAllowedIndex = lastAllowedIndex.coerceAtLeast(0)
            )
        )
    }

    @Synchronized
    fun clearActiveSession() {
        prefs.edit().remove(KEY_ACTIVE_SESSION).commit()
        stateVersion++
    }

    // ── Session History & Stats ──
    fun saveSession(record: SessionRecord) {
        val arr = readJsonArray(KEY_SESSIONS)
        val obj = JSONObject()
            .put("date", record.date)
            .put("subject", record.subject)
            .put("duration_seconds", record.durationSeconds)
            .put("drift_count", record.driftCount)
            .put("focus_score", record.focusScore)
            .put("finished_at", record.finishedAt)
        arr.put(obj)
        val trimmed = JSONArray()
        val start = (arr.length() - 500).coerceAtLeast(0)
        for (i in start until arr.length()) {
            trimmed.put(arr.get(i))
        }
        prefs.edit().putString(KEY_SESSIONS, trimmed.toString()).commit()
    }

    fun getRecentSessions(limit: Int = 20): List<SessionRecord> {
        val arr = readJsonArray(KEY_SESSIONS)
        val out = mutableListOf<SessionRecord>()
        for (i in arr.length() - 1 downTo 0) {
            if (out.size >= limit) break
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                SessionRecord(
                    date = o.optString("date"),
                    subject = o.optString("subject"),
                    durationSeconds = o.optInt("duration_seconds"),
                    driftCount = o.optInt("drift_count"),
                    focusScore = o.optInt("focus_score"),
                    finishedAt = o.optLong("finished_at")
                )
            )
        }
        return out
    }

    fun clearAllSessions() {
        prefs.edit()
            .remove(KEY_SESSIONS)
            .remove(KEY_LAST_SUMMARY)
            .apply()
    }

    fun getLastSession(): SessionRecord? {
        val raw = prefs.getString(KEY_LAST_SUMMARY, null) ?: return null
        return try {
            val o = JSONObject(raw)
            SessionRecord(
                date = o.optString("date"),
                subject = o.optString("subject"),
                durationSeconds = o.optInt("duration_seconds"),
                driftCount = o.optInt("drift_count"),
                focusScore = o.optInt("focus_score"),
                finishedAt = o.optLong("finished_at")
            )
        } catch (_: Exception) {
            null
        }
    }

    fun saveLastSummary(record: SessionRecord) {
        val o = JSONObject()
            .put("date", record.date)
            .put("subject", record.subject)
            .put("duration_seconds", record.durationSeconds)
            .put("drift_count", record.driftCount)
            .put("focus_score", record.focusScore)
            .put("finished_at", record.finishedAt)
        prefs.edit().putString(KEY_LAST_SUMMARY, o.toString()).commit()
    }

    fun clearLastSummary() {
        prefs.edit().remove(KEY_LAST_SUMMARY).apply()
    }

    fun getStatsSummary(): StatsSummary {
        val arr = readJsonArray(KEY_SESSIONS)
        val today = LocalDate.now()
        val todayStr = today.toString()
        var todaySec = 0
        var totalSec = 0L
        val activeDays = mutableSetOf<LocalDate>()

        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val sec = o.optInt("duration_seconds", 0).coerceAtLeast(0)
            totalSec += sec
            val ds = o.optString("date").take(10)
            if (ds == todayStr) todaySec += sec
            try {
                if (sec >= 60) activeDays.add(LocalDate.parse(ds))
            } catch (_: Exception) {
            }
        }

        var streak = 0
        var cursor = if (activeDays.contains(today)) today else today.minusDays(1)
        while (activeDays.contains(cursor)) {
            streak++
            cursor = cursor.minusDays(1)
        }

        val totalHours = ((totalSec / 3600.0) * 10.0).roundToInt() / 10.0
        return StatsSummary(
            todayMinutes = todaySec / 60,
            streakDays = streak,
            totalSessions = arr.length(),
            totalHours = totalHours
        )
    }

    fun getDailyGoalProgress(): DailyGoalProgress {
        val todayMin = getStatsSummary().todayMinutes
        val goalMin = dailyGoalMinutes
        val pct = min(100, ((todayMin.toDouble() / goalMin.toDouble()) * 100.0).roundToInt())
        return DailyGoalProgress(studiedMinutes = todayMin, goalMinutes = goalMin, pct = pct)
    }

    fun getWeeklyGoalProgress(): WeeklyGoalProgress {
        val today = LocalDate.now()
        val weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.SATURDAY))
        val weekEnd = weekStart.plusDays(6)
        val arr = readJsonArray(KEY_SESSIONS)
        var studiedSec = 0
        var count = 0
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val ds = o.optString("date").take(10)
            val d = try {
                LocalDate.parse(ds)
            } catch (_: Exception) {
                continue
            }
            if (!d.isBefore(weekStart) && !d.isAfter(weekEnd)) {
                studiedSec += o.optInt("duration_seconds", 0).coerceAtLeast(0)
                count++
            }
        }
        val goalH = weeklyGoalHours
        val studiedH = studiedSec / 3600.0
        val pct = min(100, ((studiedSec.toDouble() / (goalH * 3600.0)) * 100.0).roundToInt())
        return WeeklyGoalProgress(
            weekStart = weekStart.toString(),
            weekEnd = weekEnd.toString(),
            studiedHours = ((studiedH * 10.0).roundToInt()) / 10.0,
            goalHours = goalH,
            pct = pct,
            sessionsCount = count
        )
    }

    fun getCalendarHeatmap(days: Int = 30): List<HeatmapCell> {
        val n = days.coerceIn(7, 60)
        val today = LocalDate.now()
        val arr = readJsonArray(KEY_SESSIONS)
        val totals = mutableMapOf<String, Int>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val ds = o.optString("date").take(10)
            if (ds.isNotEmpty()) {
                totals[ds] = (totals[ds] ?: 0) + o.optInt("duration_seconds", 0).coerceAtLeast(0)
            }
        }
        val maxSec = (totals.values.maxOrNull() ?: 1).coerceAtLeast(1)
        val cells = mutableListOf<HeatmapCell>()
        for (offset in (n - 1) downTo 0) {
            val d = today.minusDays(offset.toLong()).toString()
            val sec = totals[d] ?: 0
            val intensity = when {
                sec == 0 -> 0
                sec < maxSec * 0.25 -> 1
                sec < maxSec * 0.50 -> 2
                sec < maxSec * 0.75 -> 3
                else -> 4
            }
            cells.add(HeatmapCell(date = d, seconds = sec, intensity = intensity))
        }
        return cells
    }

    fun getLast7DaysPulse(): List<DayPulse> {
        val today = LocalDate.now()
        val arr = readJsonArray(KEY_SESSIONS)
        val totals = mutableMapOf<String, Int>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val ds = o.optString("date").take(10)
            if (ds.isNotEmpty()) {
                totals[ds] = (totals[ds] ?: 0) + o.optInt("duration_seconds", 0).coerceAtLeast(0)
            }
        }
        val dayLabels = mapOf(
            DayOfWeek.SATURDAY to "س",
            DayOfWeek.SUNDAY to "ح",
            DayOfWeek.MONDAY to "ن",
            DayOfWeek.TUESDAY to "ث",
            DayOfWeek.WEDNESDAY to "ر",
            DayOfWeek.THURSDAY to "خ",
            DayOfWeek.FRIDAY to "ج"
        )
        val out = mutableListOf<DayPulse>()
        for (offset in 6 downTo 0) {
            val d = today.minusDays(offset.toLong())
            val ds = d.toString()
            val min = (totals[ds] ?: 0) / 60
            out.add(DayPulse(label = dayLabels[d.dayOfWeek] ?: "•", date = ds, minutes = min))
        }
        return out
    }

    // ── Daily Study Plan Tasks (100% Offline) ──
    fun getDailyTasks(): List<DailyTask> {
        val todayStr = LocalDate.now().toString()
        val raw = prefs.getString(KEY_DAILY_TASKS, null)
        val arr = if (raw.isNullOrBlank()) {
            // Seed clean starter tasks on first launch of the Plan tab
            val seeded = JSONArray().apply {
                put(JSONObject().put("id", "t1").put("title", "مراجعة الدرس الأساسي وحل 5 تمارين").put("subject", "رياضيات").put("duration", 45).put("done", false).put("date", todayStr))
                put(JSONObject().put("id", "t2").put("title", "تلخيص أهم القوانين والملاحظات").put("subject", "فيزياء").put("duration", 50).put("done", false).put("date", todayStr))
                put(JSONObject().put("id", "t3").put("title", "حفظ ومراجعة الورد اليومي").put("subject", "القرآن").put("duration", 25).put("done", false).put("date", todayStr))
            }
            prefs.edit().putString(KEY_DAILY_TASKS, seeded.toString()).apply()
            seeded
        } else {
            try {
                JSONArray(raw)
            } catch (_: Exception) {
                JSONArray()
            }
        }
        val list = mutableListOf<DailyTask>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            val title = o.optString("title").trim()
            if (id.isBlank() || title.isBlank()) continue
            list.add(
                DailyTask(
                    id = id,
                    title = title,
                    subject = o.optString("subject").trim(),
                    durationMinutes = o.optInt("duration", 45).coerceIn(5, 360),
                    done = o.optBoolean("done", false)
                )
            )
        }
        return list
    }

    private fun writeDailyTasks(tasks: List<DailyTask>) {
        val todayStr = LocalDate.now().toString()
        val out = JSONArray()
        tasks.take(40).forEach { t ->
            out.put(
                JSONObject()
                    .put("id", t.id)
                    .put("title", t.title.take(80))
                    .put("subject", t.subject.take(40))
                    .put("duration", t.durationMinutes.coerceIn(5, 360))
                    .put("done", t.done)
                    .put("date", todayStr)
            )
        }
        prefs.edit().putString(KEY_DAILY_TASKS, out.toString()).apply()
    }

    fun addDailyTask(title: String, subject: String, durationMinutes: Int): DailyTask? {
        val clean = title.trim()
        if (clean.isEmpty()) return null
        val t = DailyTask(
            id = "t_${System.currentTimeMillis()}",
            title = clean,
            subject = subject.trim(),
            durationMinutes = durationMinutes.coerceIn(5, 360),
            done = false
        )
        val next = listOf(t) + getDailyTasks()
        writeDailyTasks(next)
        return t
    }

    fun toggleDailyTask(id: String) {
        val next = getDailyTasks().map { if (it.id == id) it.copy(done = !it.done) else it }
        writeDailyTasks(next)
    }

    fun deleteDailyTask(id: String) {
        val next = getDailyTasks().filter { it.id != id }
        writeDailyTasks(next)
    }

    fun getProfiles(): List<FocusProfile> {
        val arr = readJsonArray(KEY_PROFILES)
        val list = mutableListOf<FocusProfile>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name").trim()
            if (name.isEmpty()) continue
            val pkgsArr = o.optJSONArray("packages") ?: JSONArray()
            val pkgs = mutableListOf<String>()
            for (j in 0 until pkgsArr.length()) {
                val p = pkgsArr.optString(j)
                if (p.isNotBlank()) pkgs.add(p)
            }
            list.add(
                FocusProfile(
                    name = name,
                    subject = o.optString("subject"),
                    durationMinutes = o.optInt("duration_minutes", 45).coerceIn(1, 720),
                    packages = pkgs
                )
            )
        }
        return list
    }

    fun saveProfile(profile: FocusProfile) {
        val cleanName = profile.name.trim().take(32)
        if (cleanName.isEmpty()) return
        val existing = getProfiles().filter { it.name != cleanName }.toMutableList()
        existing.add(0, profile.copy(name = cleanName))
        val out = JSONArray()
        existing.take(12).forEach { p ->
            val pkgsArr = JSONArray()
            p.packages.forEach { pkgsArr.put(it) }
            out.put(
                JSONObject()
                    .put("name", p.name)
                    .put("subject", p.subject.trim().take(60))
                    .put("duration_minutes", p.durationMinutes.coerceIn(1, 720))
                    .put("packages", pkgsArr)
            )
        }
        prefs.edit().putString(KEY_PROFILES, out.toString()).apply()
    }

    fun deleteProfile(name: String) {
        val remaining = getProfiles().filter { it.name != name }
        val out = JSONArray()
        remaining.forEach { p ->
            val pkgsArr = JSONArray()
            p.packages.forEach { pkgsArr.put(it) }
            out.put(
                JSONObject()
                    .put("name", p.name)
                    .put("subject", p.subject)
                    .put("duration_minutes", p.durationMinutes)
                    .put("packages", pkgsArr)
            )
        }
        prefs.edit().putString(KEY_PROFILES, out.toString()).apply()
    }

    private fun readJsonArray(key: String): JSONArray {
        val raw = prefs.getString(key, "[]") ?: "[]"
        return try {
            JSONArray(raw)
        } catch (_: Exception) {
            JSONArray()
        }
    }

    companion object {
        @Volatile var stateVersion: Long = 0L

        private const val MIN_VALID_WALL_MS = 1704067200000L // 2024-01-01 UTC
        private const val KEY_SELECTED_PKGS = "selected_pkgs"
        private const val KEY_SUBJECT = "last_subject"
        private const val KEY_DURATION_MIN = "last_duration_min"
        private const val KEY_STRICT_MODE = "strict_mode_default"
        private const val KEY_DAILY_GOAL_MIN = "daily_goal_min"
        private const val KEY_WEEKLY_GOAL_HOURS = "weekly_goal_hours"
        private const val KEY_DARK_THEME = "dark_theme"
        private const val KEY_SOUND_ENABLED = "sound_enabled"
        private const val KEY_STEALTH_ENABLED = "stealth_enabled"
        private const val KEY_STEALTH_EDGE = "stealth_edge"
        private const val KEY_STEALTH_OPACITY = "stealth_opacity"
        private const val KEY_STEALTH_Y_FRAC = "stealth_y_frac"
        private const val KEY_ACTIVE_SESSION = "active_session_state"
        private const val KEY_HAS_SEEN_WELCOME = "has_seen_welcome"
        private const val KEY_SESSIONS = "sessions_json"
        private const val KEY_LAST_SUMMARY = "last_summary"
        private const val KEY_PROFILES = "profiles_json"
        private const val KEY_MOOD_THEME = "mood_theme"
        private const val KEY_STUDENT_NAME = "student_name"
        private const val KEY_SOUND_KIND = "sound_kind"
        private const val KEY_SOUND_VOLUME = "sound_volume"
        private const val KEY_DAILY_TASKS = "daily_tasks_json"
        private const val KEY_QURAN_HIFZ_PAGE = "quran_hifz_page"
        private const val KEY_QURAN_REV_PAGE = "quran_rev_page"
        private const val KEY_QURAN_HIFZ_DONE = "quran_hifz_done"
        private const val KEY_QURAN_REV_DONE = "quran_rev_done"
    }
}
