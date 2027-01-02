package com.muaskar.focus.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable

/**
 * 4 Live Cosmic Mood Themes matching desktop Muaskar V6 Cockpit:
 * - nebula (سديم — Violet / Electric Blue)
 * - aurora (شفق — Emerald / Cyan)
 * - ember (جمر — Amber / Crimson Coral)
 * - crystal (كريستال — Ice Cyan / Sapphire)
 */
data class MoodTheme(
    val id: String,
    val label: String,
    val bgRoot: Int,
    val bgCard: Int,
    val borderColor: Int,
    val accent: Int,
    val accent2: Int,
    val accentSoft: Int,
    val heroStart: Int,
    val heroEnd: Int,
    val dialGlow: Int
)

object MoodPalette {

    val NEBULA = MoodTheme(
        id = "nebula",
        label = "سديم",
        bgRoot = Color.parseColor("#080716"),
        bgCard = Color.parseColor("#13112B"),
        borderColor = Color.parseColor("#2E285A"),
        accent = Color.parseColor("#8B5CF6"),
        accent2 = Color.parseColor("#3B82F6"),
        accentSoft = Color.parseColor("#2B8B5CF6"),
        heroStart = Color.parseColor("#1E1542"),
        heroEnd = Color.parseColor("#0F1733"),
        dialGlow = Color.parseColor("#A78BFA")
    )

    val AURORA = MoodTheme(
        id = "aurora",
        label = "شفق",
        bgRoot = Color.parseColor("#051114"),
        bgCard = Color.parseColor("#0C2025"),
        borderColor = Color.parseColor("#1B434B"),
        accent = Color.parseColor("#10B981"),
        accent2 = Color.parseColor("#06B6D4"),
        accentSoft = Color.parseColor("#2810B981"),
        heroStart = Color.parseColor("#0D2F2D"),
        heroEnd = Color.parseColor("#091E29"),
        dialGlow = Color.parseColor("#34D399")
    )

    val EMBER = MoodTheme(
        id = "ember",
        label = "جمر",
        bgRoot = Color.parseColor("#120A09"),
        bgCard = Color.parseColor("#211210"),
        borderColor = Color.parseColor("#472520"),
        accent = Color.parseColor("#F59E0B"),
        accent2 = Color.parseColor("#F43F5E"),
        accentSoft = Color.parseColor("#2AF59E0B"),
        heroStart = Color.parseColor("#331811"),
        heroEnd = Color.parseColor("#21101C"),
        dialGlow = Color.parseColor("#FBBF24")
    )

    val CRYSTAL = MoodTheme(
        id = "crystal",
        label = "كريستال",
        bgRoot = Color.parseColor("#060D1A"),
        bgCard = Color.parseColor("#0F1B33"),
        borderColor = Color.parseColor("#223961"),
        accent = Color.parseColor("#38BDF8"),
        accent2 = Color.parseColor("#818CF8"),
        accentSoft = Color.parseColor("#2A38BDF8"),
        heroStart = Color.parseColor("#11264D"),
        heroEnd = Color.parseColor("#0D1B38"),
        dialGlow = Color.parseColor("#7DD3FC")
    )

    val ALL = listOf(NEBULA, AURORA, EMBER, CRYSTAL)

    fun byId(id: String?): MoodTheme = when (id) {
        "aurora" -> AURORA
        "ember" -> EMBER
        "crystal" -> CRYSTAL
        else -> NEBULA
    }

    fun makePrimaryButtonBg(theme: MoodTheme, cornerDp: Float, density: Float): GradientDrawable {
        return GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(theme.accent, theme.accent2)
        ).apply {
            cornerRadius = cornerDp * density
        }
    }

    fun makeHeroCardBg(theme: MoodTheme, cornerDp: Float, density: Float): GradientDrawable {
        return GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(theme.heroStart, theme.heroEnd)
        ).apply {
            cornerRadius = cornerDp * density
            setStroke((1.1f * density).toInt().coerceAtLeast(1), theme.borderColor)
        }
    }

    fun makeCardBg(theme: MoodTheme, cornerDp: Float, density: Float): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerDp * density
            setColor(theme.bgCard)
            setStroke((1f * density).toInt().coerceAtLeast(1), theme.borderColor)
        }
    }
}
