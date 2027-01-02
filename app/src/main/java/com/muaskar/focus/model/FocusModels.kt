package com.muaskar.focus.model

import android.graphics.drawable.Drawable
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class AppEntry(
    val packageName: String,
    val label: String,
    val icon: Drawable?,
    val isWebApp: Boolean = false,
    val badgeLabel: String? = null
)

data class SessionRecord(
    val date: String,
    val subject: String,
    val durationSeconds: Int,
    val driftCount: Int,
    val focusScore: Int,
    val finishedAt: Long
)

/**
 * Persisted active focus session state stored in Device-Protected Storage
 * so the strict lock survives force-stop, task swipe, crash, clock tampering,
 * and full device reboot (including before first unlock).
 */
data class ActiveSessionState(
    val active: Boolean,
    val subject: String,
    val allowedPackages: List<String>,
    val linkedPackages: List<String> = emptyList(),
    val totalSeconds: Int,
    val startWallMs: Long,
    val endWallMs: Long,
    val remainingMsSnapshot: Long,
    val lastHeartbeatWallMs: Long,
    val lastElapsedRealtimeMs: Long = 0L,
    val lastBootCount: Int = -1,
    val driftCount: Int,
    val lastAllowedIndex: Int,
    val strictMode: Boolean
)

data class FocusProfile(
    val name: String,
    val subject: String,
    val durationMinutes: Int,
    val packages: List<String>
)

data class HeatmapCell(
    val date: String,
    val seconds: Int,
    val intensity: Int // 0..4
)

data class DayPulse(
    val label: String,
    val date: String,
    val minutes: Int
)

data class DailyTask(
    val id: String,
    val title: String,
    val subject: String,
    val durationMinutes: Int,
    val done: Boolean
)

data class RankTierInfo(
    val title: String,
    val nextTitle: String,
    val currentHours: Double,
    val targetHours: Int,
    val pct: Int,
    val emoji: String
)

data class FocusScoreBreakdown(
    val baseScore: Int,
    val driftCount: Int,
    val driftPenalty: Double,
    val finalScore: Int,
    val gradeLabel: String
)

data class DailyGoalProgress(
    val studiedMinutes: Int,
    val goalMinutes: Int,
    val pct: Int
)

data class WeeklyGoalProgress(
    val weekStart: String,
    val weekEnd: String,
    val studiedHours: Double,
    val goalHours: Int,
    val pct: Int,
    val sessionsCount: Int
)

data class StatsSummary(
    val todayMinutes: Int,
    val streakDays: Int,
    val totalSessions: Int,
    val totalHours: Double
)

/** Matches Muaskar_Windows.py compute_focus_score / get_focus_score_breakdown formula. */
object FocusScoring {
    /** Packages blocked during strict lock to prevent uninstalling, force-stopping, or clock tampering. */
    val TAMPER_PACKAGES: Set<String> = setOf(
        "com.android.settings",
        "com.android.settings.intelligence",
        "com.google.android.settings.intelligence",
        "com.google.android.packageinstaller",
        "com.android.packageinstaller",
        "com.samsung.android.packageinstaller",
        "com.miui.packageinstaller",
        "com.google.android.permissioncontroller",
        "com.android.permissioncontroller",
        "com.miui.securitycenter",
        "com.miui.powerkeeper",
        "com.miui.securityadd",
        "com.coloros.safecenter",
        "com.oplus.safecenter",
        "com.oppo.safe",
        "com.huawei.systemmanager",
        "com.hihonor.systemmanager",
        "com.samsung.android.lool",
        "com.samsung.android.sm",
        "com.samsung.android.sm_cn",
        "com.samsung.android.forest",
        "com.samsung.android.app.routines",
        "com.vivo.permissionmanager",
        "com.iqoo.secure",
        "com.google.android.apps.wellbeing",
        "com.android.vending",
        "com.android.vpndialogs",
        "com.android.shell",
        "com.android.development"
    )

    fun computeBreakdown(durationSeconds: Int, driftCount: Int): FocusScoreBreakdown {
        val drifts = max(0, driftCount)
        val driftPenalty = min(50.0, drifts * 6.0)
        val finalScore = max(15.0, min(100.0, 100.0 - driftPenalty)).roundToInt()
        val label = when {
            finalScore >= 90 -> "تركيز استثنائي"
            finalScore >= 75 -> "تركيز ممتاز"
            finalScore >= 60 -> "تركيز جيد"
            finalScore >= 40 -> "قابل للتحسين"
            else -> "تشتت مرتفع"
        }
        return FocusScoreBreakdown(
            baseScore = 100,
            driftCount = drifts,
            driftPenalty = driftPenalty,
            finalScore = finalScore,
            gradeLabel = label
        )
    }

    fun formatClock(totalSeconds: Int): String {
        val s = max(0, totalSeconds)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return String.format("%02d:%02d:%02d", h, m, sec)
    }

    fun formatCompactDuration(minutes: Int): String {
        val m = max(1, minutes)
        val h = m / 60
        val rem = m % 60
        return when {
            h == 0 -> "$rem د"
            rem == 0 -> "$h س"
            else -> "$h س $rem د"
        }
    }

    fun formatArabicDurationLabel(minutes: Int): String {
        val m = max(1, minutes)
        val h = m / 60
        val rem = m % 60
        return when {
            h == 0 -> "$rem دقيقة"
            h == 1 && rem == 0 -> "ساعة كاملة · 60 دقيقة"
            h == 1 && rem == 30 -> "ساعة ونصف · 90 دقيقة"
            h == 2 && rem == 0 -> "ساعتان · 120 دقيقة"
            h == 2 && rem == 30 -> "ساعتان ونصف · 150 دقيقة"
            rem == 0 -> "$h ساعات · $m دقيقة"
            else -> "$h س و $rem د · $m دقيقة"
        }
    }

    fun formatFinishTimeFromNow(durationSeconds: Int): String {
        return try {
            val end = LocalTime.now().plusSeconds(max(0, durationSeconds).toLong())
            val h24 = end.hour
            val period = if (h24 < 12) "ص" else "م"
            val h12 = when {
                h24 == 0 -> 12
                h24 > 12 -> h24 - 12
                else -> h24
            }
            val fmt = DateTimeFormatter.ofPattern("mm")
            String.format("%d:%s %s", h12, end.format(fmt), period)
        } catch (_: Exception) {
            ""
        }
    }
}

/** Matches desktop V6 Rank Ladder progression. */
object FocusRankLadder {
    private val TIERS = listOf(
        Triple(0, "بداية بطل", "🌱"),
        Triple(5, "مقاتل تركيز", "⚔️"),
        Triple(15, "نجم مذاكرة", "⭐"),
        Triple(40, "أسطورة", "👑"),
        Triple(100, "دحيح جمهورية", "🏆")
    )

    fun compute(totalHours: Double): RankTierInfo {
        var idx = 0
        for (i in TIERS.indices) {
            if (totalHours >= TIERS[i].first) idx = i
        }
        val cur = TIERS[idx]
        val next = TIERS.getOrNull(idx + 1)
        return if (next == null) {
            RankTierInfo(
                title = cur.second,
                nextTitle = "أعلى رتبة!",
                currentHours = totalHours,
                targetHours = cur.first.coerceAtLeast(1),
                pct = 100,
                emoji = cur.third
            )
        } else {
            val span = (next.first - cur.first).coerceAtLeast(1)
            val progress = ((totalHours - cur.first) / span * 100.0).roundToInt().coerceIn(0, 100)
            RankTierInfo(
                title = cur.second,
                nextTitle = next.second,
                currentHours = totalHours,
                targetHours = next.first,
                pct = progress,
                emoji = cur.third
            )
        }
    }
}

/** Clickable rotating focus mottos matching desktop V6 command stage. */
object FocusMottos {
    val LIST = listOf(
        "التركيز الآن يختصر عليك ساعات من الضغط لاحقاً.",
        "خطوة هادئة متواصلة تهزم ألف محاولة متقطعة.",
        "أغلق الضوضاء لخمسين دقيقة واصنع فرقاً حقيقياً.",
        "كل جلسة مكتملة ترفع رتبتك وتبني عادتك القوية.",
        "ابدأ بأهم مهمة أولاً.. الباقي سيصبح أسهل.",
        "مستقبلك يُصنع في الدقائق التي تقرر فيها ألا تستسلم."
    )
}

